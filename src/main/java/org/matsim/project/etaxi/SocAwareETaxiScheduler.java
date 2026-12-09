package org.matsim.project.etaxi;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Supplier;
import java.util.stream.Collectors;

import org.matsim.api.core.v01.Id;
import org.matsim.api.core.v01.network.Link;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.matsim.contrib.drt.passenger.DrtRequest;
import org.matsim.contrib.dvrp.fleet.DvrpVehicle;
import org.matsim.contrib.dvrp.fleet.Fleet;
import org.matsim.contrib.dvrp.path.VrpPathWithTravelData;
import org.matsim.contrib.dvrp.schedule.Schedule;
import org.matsim.contrib.etaxi.ETaxiChargingTask;
import org.matsim.contrib.etaxi.ETaxiScheduler;
import org.matsim.contrib.ev.charging.ChargingEstimations;
import org.matsim.contrib.ev.charging.ChargingStrategy;
import org.matsim.contrib.ev.charging.ChargingWithAssignmentLogic;
import org.matsim.contrib.ev.fleet.ElectricFleet;
import org.matsim.contrib.ev.fleet.ElectricVehicle;
import org.matsim.contrib.ev.infrastructure.Charger;
import org.matsim.contrib.ev.infrastructure.ChargingInfrastructure;
import org.matsim.contrib.taxi.run.TaxiConfigGroup;
import org.matsim.contrib.taxi.scheduler.TaxiScheduleInquiry;
import org.matsim.core.api.experimental.events.EventsManager;
import org.matsim.core.mobsim.framework.MobsimTimer;
import org.matsim.core.router.util.LeastCostPathCalculator;
import org.matsim.core.router.util.TravelTime;
import org.matsim.project.NetworkBasedEnergyConsumption;

public class SocAwareETaxiScheduler extends ETaxiScheduler {
	private static final Logger log = LogManager.getLogger(SocAwareETaxiScheduler.class);
	private static final int MAX_CACHED_ROUTES = 20_000;
	private static final double ENERGY_EPSILON = 1e-6;

	private final ElectricFleet electricFleet;
	private final ChargingInfrastructure chargingInfrastructure;
	private final ChargingStrategy.Factory chargingStrategyFactory;
	private final Map<String, UnassignableRequestInfo> unresolvedRequests = new LinkedHashMap<>();
	private int successfulChargingInsertionCount;
	private final Map<RouteCacheKey, CachedRouteStats> routeCache = new LinkedHashMap<>(16, 0.75f, true) {
		@Override
		protected boolean removeEldestEntry(Map.Entry<RouteCacheKey, CachedRouteStats> eldest) {
			return size() > MAX_CACHED_ROUTES;
		}
	};

	public SocAwareETaxiScheduler(TaxiConfigGroup taxiCfg, Fleet fleet, TaxiScheduleInquiry taxiScheduleInquiry,
			TravelTime travelTime, Supplier<LeastCostPathCalculator> routerCreator, EventsManager eventsManager,
			MobsimTimer mobsimTimer, ChargingStrategy.Factory chargingStrategyFactory, ElectricFleet electricFleet,
			ChargingInfrastructure chargingInfrastructure) {
		super(taxiCfg, fleet, taxiScheduleInquiry, travelTime, routerCreator, eventsManager, mobsimTimer,
				chargingStrategyFactory);
		this.electricFleet = electricFleet;
		this.chargingInfrastructure = chargingInfrastructure;
		this.chargingStrategyFactory = chargingStrategyFactory;
	}

	@Override
	public void scheduleRequest(DvrpVehicle vehicle, DrtRequest request, VrpPathWithTravelData vrpPath) {
		tryScheduleRequest(vehicle, request, vrpPath);
	}

	public boolean tryScheduleRequest(DvrpVehicle vehicle, DrtRequest request, VrpPathWithTravelData vrpPath) {
		ElectricVehicle ev = electricFleet.getElectricVehicles().get(vehicle.getId());
		if (ev == null) {
			super.scheduleRequest(vehicle, request, vrpPath);
			unresolvedRequests.remove(request.getId().toString());
			return true;
		}

		if (!(ev.getDriveEnergyConsumption() instanceof NetworkBasedEnergyConsumption energyConsumption)) {
			log.info("Skipping SOC-aware scheduling for vehicle {} because drive energy model is {}",
					vehicle.getId(), ev.getDriveEnergyConsumption().getClass().getName());
			super.scheduleRequest(vehicle, request, vrpPath);
			unresolvedRequests.remove(request.getId().toString());
			return true;
		}

		CachedRouteStats occupiedRoute = getCachedRouteStats(request.getFromLink(), request.getToLink(),
				energyConsumption);
		double availableCharge = ev.getBattery().getCharge();
		double directChainEnergy = calcPathEnergy(energyConsumption, vrpPath, false)
				+ occupiedRoute.loadedEnergy();

		if (availableCharge >= directChainEnergy) {
			super.scheduleRequest(vehicle, request, vrpPath);
			unresolvedRequests.remove(request.getId().toString());
			return true;
		}

		ChargingInsertion chargingInsertion = findChargingInsertion(ev, request, vrpPath, occupiedRoute, availableCharge,
				ev.getBattery().getCapacity(), energyConsumption);
		if (chargingInsertion == null) {
			unresolvedRequests.put(request.getId().toString(),
					new UnassignableRequestInfo(request, calcPathEnergy(energyConsumption, vrpPath, false),
							occupiedRoute.loadedEnergy(), directChainEnergy, availableCharge));
			return false;
		}

		VrpPathWithTravelData pathToCharger = calcPath(chargingInsertion.fromLink(),
				chargingInsertion.charger().getLink(), vrpPath.getDepartureTime());
		if (!scheduleChargingWithEstimatedArrivalSoc(vehicle, ev, chargingInsertion.charger(), pathToCharger)) {
			unresolvedRequests.put(request.getId().toString(),
					new UnassignableRequestInfo(request, calcPathEnergy(energyConsumption, vrpPath, false),
							occupiedRoute.loadedEnergy(), directChainEnergy, availableCharge));
			return false;
		}
		Schedule schedule = vehicle.getSchedule();
		ETaxiChargingTask chargingTask = (ETaxiChargingTask)schedule.getTasks().get(schedule.getTaskCount() - 2);
		VrpPathWithTravelData postChargePickupPath = calcPath(chargingInsertion.charger().getLink(),
				request.getFromLink(), chargingTask.getEndTime());

		unresolvedRequests.remove(request.getId().toString());
		successfulChargingInsertionCount++;
		//String successMessage = String.format(
		//		"Scheduled DRIVE_TO_CHARGER before request %s for vehicle %s via charger %s "
		//				+ "(driveTaskInserted=%s, preChargeRequiredEnergy=%s, availableCharge=%s)",
		//		request.getId(), vehicle.getId(), chargingInsertion.charger().getId(), pathToCharger.getLinkCount() > 1,
		//		directChainEnergy, availableCharge);
		//log.info(successMessage);
		super.scheduleRequest(vehicle, request, postChargePickupPath);
		return true;
	}

	@Override
	public void scheduleCharging(DvrpVehicle vehicle, ElectricVehicle ev, Charger charger, VrpPathWithTravelData vrpPath) {
		scheduleChargingWithEstimatedArrivalSoc(vehicle, ev, charger, vrpPath);
	}

	private ChargingInsertion findChargingInsertion(ElectricVehicle ev, DrtRequest request,
			VrpPathWithTravelData directPickupPath,
			CachedRouteStats occupiedRoute, double availableCharge, double batteryCapacity,
			NetworkBasedEnergyConsumption energyConsumption) {
		ChargingInsertion bestInsertion = null;

		for (Charger charger : chargingInfrastructure.getChargers().values()) {
			if (!isCompatible(ev, charger)) {
				continue;
			}

			CachedRouteStats pathToCharger = getCachedRouteStats(directPickupPath.getFromLink(), charger.getLink(),
					energyConsumption);
			double energyToCharger = pathToCharger.unloadedEnergy();
			if (energyToCharger > availableCharge) {
				continue;
			}

			CachedRouteStats postChargePickup = getCachedRouteStats(charger.getLink(), request.getFromLink(),
					energyConsumption);
			double postChargePickupEnergy = postChargePickup.unloadedEnergy();
			double postChargeOccupiedEnergy = occupiedRoute.loadedEnergy();

			if (postChargePickupEnergy + postChargeOccupiedEnergy > batteryCapacity) {
				continue;
			}

			double detourScore = pathToCharger.travelTime() + postChargePickup.travelTime() + occupiedRoute.travelTime();
			if (bestInsertion == null || detourScore < bestInsertion.detourScore()) {
				bestInsertion = new ChargingInsertion(charger, directPickupPath.getFromLink(), detourScore);
			}
		}

		return bestInsertion;
	}

	private boolean isCompatible(ElectricVehicle ev, Charger charger) {
		Objects.requireNonNull(ev);
		return ev.getChargerTypes().contains(charger.getChargerType());
	}

	private double calcPathEnergy(NetworkBasedEnergyConsumption energyConsumption, VrpPathWithTravelData path,
			boolean loaded) {
		double energy = 0;
		for (int i = 1; i < path.getLinkCount(); i++) {
			energy += energyConsumption.getConsumptionForLink(path.getLink(i), loaded);
		}
		return energy;
	}

	private CachedRouteStats getCachedRouteStats(Link fromLink, Link toLink,
			NetworkBasedEnergyConsumption energyConsumption) {
		RouteCacheKey key = new RouteCacheKey(fromLink.getId(), toLink.getId());
		synchronized (routeCache) {
			CachedRouteStats cached = routeCache.get(key);
			if (cached != null) {
				return cached;
			}
		}

		VrpPathWithTravelData path = calcPath(fromLink, toLink, 0);
		CachedRouteStats computed = new CachedRouteStats(calcPathEnergy(energyConsumption, path, false),
				calcPathEnergy(energyConsumption, path, true), path.getTravelTime());
		synchronized (routeCache) {
			routeCache.put(key, computed);
			return computed;
		}
	}

	private boolean scheduleChargingWithEstimatedArrivalSoc(DvrpVehicle vehicle, ElectricVehicle ev, Charger charger,
			VrpPathWithTravelData vrpPath) {
		double currentCharge = ev.getBattery().getCharge();
		double batteryCapacity = ev.getBattery().getCapacity();
		double driveEnergy = estimateDriveEnergyToCharger(ev, vrpPath);
		double estimatedArrivalCharge = Math.max(0, currentCharge - driveEnergy);
		double energyToCharge = batteryCapacity - estimatedArrivalCharge;
		if (energyToCharge <= ENERGY_EPSILON) {
			//String skipMessage = String.format(
			//		"Skipping DRIVE_TO_CHARGER for vehicle %s via charger %s because estimated arrival charge deficit is zero "
			//				+ "(currentCharge=%s, driveEnergy=%s, batteryCapacity=%s)",
			//		vehicle.getId(), charger.getId(), currentCharge, driveEnergy, batteryCapacity);
			//log.info(skipMessage);
			return false;
		}

		Schedule schedule = vehicle.getSchedule();
		divertOrAppendDrive(schedule, vrpPath, DRIVE_TO_CHARGER);

		ChargingWithAssignmentLogic logic = (ChargingWithAssignmentLogic)charger.getLogic();
		ChargingStrategy strategy = chargingStrategyFactory.createStrategy(charger.getSpecification(), ev);
		double chargingDuration = energyToCharge / charger.getSpecification().getPlugPower();
		double chargingEndTime = vrpPath.getArrivalTime()
				+ ChargingEstimations.estimateMaxWaitTimeForNextVehicle(charger)
				+ chargingDuration;
		schedule.addTask(new ETaxiChargingTask(vrpPath.getArrivalTime(), chargingEndTime, charger, ev, -energyToCharge,
				strategy));
		logic.assignVehicle(ev, strategy);

		appendStayTask(vehicle);
		return true;
	}

	private double estimateDriveEnergyToCharger(ElectricVehicle ev, VrpPathWithTravelData vrpPath) {
		if (ev.getDriveEnergyConsumption() instanceof NetworkBasedEnergyConsumption energyConsumption) {
			return calcPathEnergy(energyConsumption, vrpPath, false);
		}

		return 0;
	}

	private record ChargingInsertion(Charger charger, Link fromLink, double detourScore) {
	}

	private record RouteCacheKey(Id<Link> fromLinkId, Id<Link> toLinkId) {
	}

	private record CachedRouteStats(double unloadedEnergy, double loadedEnergy, double travelTime) {
	}

	public List<UnassignableRequestInfo> getUnresolvedSocBlockedRequests() {
		return List.copyOf(unresolvedRequests.values());
	}

	public int getSuccessfulChargingInsertionCount() {
		return successfulChargingInsertionCount;
	}

	public record UnassignableRequestInfo(String requestId, String fromLinkId, String toLinkId,
			String passengerIds, double pickupDriveEnergy, double occupiedDriveEnergy, double totalRequiredEnergy,
			double availableCharge) {
		UnassignableRequestInfo(DrtRequest request, double pickupDriveEnergy, double occupiedDriveEnergy,
				double totalRequiredEnergy, double availableCharge) {
			this(request.getId().toString(), request.getFromLink().getId().toString(),
					request.getToLink().getId().toString(),
					request.getPassengerIds().stream().map(Object::toString).collect(Collectors.joining(",")),
					pickupDriveEnergy, occupiedDriveEnergy,
					totalRequiredEnergy, availableCharge);
		}
	}
}
