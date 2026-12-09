package org.matsim.project.etaxi;

import java.util.Collection;
import java.util.Iterator;
import java.util.stream.Stream;

import org.matsim.api.core.v01.network.Link;
import org.matsim.api.core.v01.network.Network;
import org.matsim.contrib.drt.passenger.DrtRequest;
import org.matsim.contrib.dvrp.fleet.DvrpVehicle;
import org.matsim.contrib.dvrp.passenger.PassengerRequest;
import org.matsim.contrib.taxi.optimizer.BestDispatchFinder;
import org.matsim.contrib.taxi.optimizer.UnplannedRequestInserter;
import org.matsim.contrib.taxi.optimizer.rules.IdleTaxiZonalRegistry;
import org.matsim.contrib.taxi.optimizer.rules.RuleBasedRequestInserter.Goal;
import org.matsim.contrib.taxi.optimizer.rules.RuleBasedTaxiOptimizerParams;
import org.matsim.contrib.taxi.optimizer.rules.UnplannedRequestZonalRegistry;
import org.matsim.contrib.taxi.optimizer.rules.ZonalRegisters;
import org.matsim.contrib.taxi.schedule.TaxiStayTask;
import org.matsim.core.mobsim.framework.MobsimTimer;
import org.matsim.core.router.util.TravelDisutility;
import org.matsim.core.router.util.TravelTime;

public class SocAwareRuleBasedRequestInserter implements UnplannedRequestInserter {
	private final SocAwareETaxiScheduler scheduler;
	private final BestDispatchFinder dispatchFinder;
	private final MobsimTimer timer;
	private final IdleTaxiZonalRegistry idleTaxiRegistry;
	private final UnplannedRequestZonalRegistry unplannedRequestRegistry;
	private final RuleBasedTaxiOptimizerParams params;

	public SocAwareRuleBasedRequestInserter(SocAwareETaxiScheduler scheduler, MobsimTimer timer, Network network,
			TravelTime travelTime, TravelDisutility travelDisutility, RuleBasedTaxiOptimizerParams params,
			ZonalRegisters zonalRegisters) {
		this(scheduler, timer,
				new BestDispatchFinder(scheduler.getScheduleInquiry(), network, timer, travelTime, travelDisutility),
				params, zonalRegisters);
	}

	public SocAwareRuleBasedRequestInserter(SocAwareETaxiScheduler scheduler, MobsimTimer timer,
			BestDispatchFinder dispatchFinder, RuleBasedTaxiOptimizerParams params, ZonalRegisters zonalRegisters) {
		this.scheduler = scheduler;
		this.timer = timer;
		this.dispatchFinder = dispatchFinder;
		this.params = params;
		this.idleTaxiRegistry = zonalRegisters.idleTaxiRegistry;
		this.unplannedRequestRegistry = zonalRegisters.unplannedRequestRegistry;
	}

	@Override
	public void scheduleUnplannedRequests(Collection<DrtRequest> unplannedRequests) {
		if (isReduceTP(unplannedRequests)) {
			scheduleIdleVehiclesImpl(unplannedRequests);
		} else {
			scheduleUnplannedRequestsImpl(unplannedRequests);
		}
	}

	private boolean isReduceTP(Collection<DrtRequest> unplannedRequests) {
		return switch (params.goal) {
			case MIN_PICKUP_TIME -> true;
			case MIN_WAIT_TIME -> false;
			case DEMAND_SUPPLY_EQUIL -> {
				double now = timer.getTimeOfDay();
				long awaitingReqCount = unplannedRequests.stream()
						.filter(r -> ((PassengerRequest)r).getEarliestStartTime() <= now)
						.count();
				yield awaitingReqCount > idleTaxiRegistry.getVehicleCount();
			}
		};
	}

	private void scheduleUnplannedRequestsImpl(Collection<DrtRequest> unplannedRequests) {
		int idleCount = idleTaxiRegistry.getVehicleCount();
		int nearestVehiclesLimit = params.nearestVehiclesLimit;

		Iterator<DrtRequest> reqIter = unplannedRequests.iterator();
		while (reqIter.hasNext() && idleCount > 0) {
			DrtRequest req = reqIter.next();
			Stream<DvrpVehicle> selectedVehs = idleCount > nearestVehiclesLimit
					? idleTaxiRegistry.findNearestVehicles(req.getFromLink().getFromNode(), nearestVehiclesLimit)
					: idleTaxiRegistry.vehicles();

			BestDispatchFinder.Dispatch<DrtRequest> best = dispatchFinder.findBestVehicleForRequest(req, selectedVehs);
			if (best == null) {
				return;
			}

			boolean scheduled = scheduler.tryScheduleRequest(best.vehicle, best.destination, best.path);
			if (!scheduled) {
				continue;
			}

			reqIter.remove();
			unplannedRequestRegistry.removeRequest(req);
			idleCount--;
		}
	}

	private void scheduleIdleVehiclesImpl(Collection<DrtRequest> unplannedRequests) {
		int nearestRequestsLimit = params.nearestRequestsLimit;
		Iterator<DvrpVehicle> vehIter = idleTaxiRegistry.vehicles().iterator();
		while (vehIter.hasNext() && !unplannedRequests.isEmpty()) {
			DvrpVehicle veh = vehIter.next();
			Link link = ((TaxiStayTask)veh.getSchedule().getCurrentTask()).getLink();

			Stream<DrtRequest> selectedReqs = unplannedRequests.size() > nearestRequestsLimit
					? unplannedRequestRegistry.findNearestRequests(link.getToNode(), nearestRequestsLimit)
					: unplannedRequests.stream();

			BestDispatchFinder.Dispatch<DrtRequest> best = dispatchFinder.findBestRequestForVehicle(veh, selectedReqs);
			if (best == null) {
				continue;
			}

			boolean scheduled = scheduler.tryScheduleRequest(best.vehicle, best.destination, best.path);
			if (!scheduled) {
				continue;
			}

			unplannedRequests.remove(best.destination);
			unplannedRequestRegistry.removeRequest(best.destination);
		}
	}
}
