package org.matsim.project.etaxi;

import java.util.function.Supplier;

import org.matsim.api.core.v01.network.Network;
import org.matsim.contrib.dvrp.fleet.Fleet;
import org.matsim.contrib.dvrp.optimizer.VrpOptimizer;
import org.matsim.contrib.dvrp.passenger.PassengerHandler;
import org.matsim.contrib.dvrp.run.AbstractDvrpModeQSimModule;
import org.matsim.contrib.dvrp.run.DvrpConfigGroup;
import org.matsim.contrib.dvrp.run.DvrpModes;
import org.matsim.contrib.dvrp.schedule.DriveTaskUpdater;
import org.matsim.contrib.dvrp.schedule.ScheduleTimingUpdater;
import org.matsim.contrib.dvrp.vrpagent.VrpAgentLogic;
import org.matsim.contrib.etaxi.ETaxiActionCreator;
import org.matsim.contrib.etaxi.ETaxiScheduler;
import org.matsim.contrib.etaxi.util.ETaxiStayTaskEndTimeCalculator;
import org.matsim.contrib.ev.charging.ChargingStrategy;
import org.matsim.contrib.ev.fleet.ElectricFleet;
import org.matsim.contrib.ev.infrastructure.ChargingInfrastructure;
import org.matsim.contrib.ev.infrastructure.ChargingInfrastructureUtils;
import org.matsim.contrib.taxi.analysis.TaxiEventSequenceCollector;
import org.matsim.contrib.taxi.optimizer.TaxiOptimizer;
import org.matsim.contrib.taxi.run.TaxiConfigGroup;
import org.matsim.contrib.taxi.scheduler.TaxiScheduleInquiry;
import org.matsim.contrib.taxi.util.TaxiSimulationConsistencyChecker;
import org.matsim.contrib.taxi.vrpagent.TaxiActionCreator;
import org.matsim.core.api.experimental.events.EventsManager;
import org.matsim.core.mobsim.framework.MobsimTimer;
import org.matsim.core.modal.ModalProviders;
import org.matsim.core.router.costcalculators.TravelDisutilityFactory;
import org.matsim.core.router.speedy.SpeedyALTFactory;
import org.matsim.core.router.util.LeastCostPathCalculator;
import org.matsim.core.router.util.TravelDisutility;
import org.matsim.core.router.util.TravelTime;

import com.google.inject.Inject;

public class SocAwareETaxiModeOptimizerQSimModule extends AbstractDvrpModeQSimModule {
	private final TaxiConfigGroup taxiCfg;

	public SocAwareETaxiModeOptimizerQSimModule(TaxiConfigGroup taxiCfg) {
		super(taxiCfg.getMode());
		this.taxiCfg = taxiCfg;
	}

	@Override
	protected void configureQSim() {
		addModalComponent(TaxiOptimizer.class,
				new ModalProviders.AbstractProvider<>(taxiCfg.getMode(), DvrpModes::mode) {
					@Inject
					private MobsimTimer timer;

					@Inject
					private EventsManager events;

					@Override
					public TaxiOptimizer get() {
						var travelTime = getModalInstance(TravelTime.class);
						var fleet = getModalInstance(Fleet.class);
						var network = getModalInstance(Network.class);
						var eTaxiScheduler = (SocAwareETaxiScheduler)getModalInstance(ETaxiScheduler.class);
						var travelDisutility = getModalInstance(TravelDisutilityFactory.class)
								.createTravelDisutility(travelTime);
						var chargingInfrastructure = getModalInstance(ChargingInfrastructure.class);
						var scheduleTimingUpdater = getModalInstance(ScheduleTimingUpdater.class);
						return new SocAwareETaxiOptimizerProvider(events, taxiCfg, fleet, network, timer, travelTime,
								travelDisutility, eTaxiScheduler, scheduleTimingUpdater, chargingInfrastructure,
								getConfig()).get();
					}
				});

		bindModal(ChargingInfrastructure.class).toProvider(modalProvider(
				getter -> ChargingInfrastructureUtils.createModalNetworkChargers(getter.get(ChargingInfrastructure.class),
						getter.getModal(Network.class), getMode()))).asEagerSingleton();

		addModalComponent(ETaxiScheduler.class,
				new ModalProviders.AbstractProvider<>(taxiCfg.getMode(), DvrpModes::mode) {
					@Inject
					private MobsimTimer timer;

					@Inject
					private EventsManager events;

					@Inject
					private ElectricFleet electricFleet;

					@Override
					public ETaxiScheduler get() {
						var travelTime = getModalInstance(TravelTime.class);
						var fleet = getModalInstance(Fleet.class);
						var chargingInfrastructure = getModalInstance(ChargingInfrastructure.class);
						var taxiScheduleInquiry = new TaxiScheduleInquiry(taxiCfg, timer);
						var network = getModalInstance(Network.class);
						var travelDisutility = getModalInstance(TravelDisutilityFactory.class)
								.createTravelDisutility(travelTime);
						var speedyALTFactory = new SpeedyALTFactory();
						Supplier<LeastCostPathCalculator> routerCreator = () -> speedyALTFactory.createPathCalculator(
								network, travelDisutility, travelTime);
						var chargingStrategyFactory = getModalInstance(ChargingStrategy.Factory.class);
						return new SocAwareETaxiScheduler(taxiCfg, fleet, taxiScheduleInquiry, travelTime, routerCreator,
								events, timer, chargingStrategyFactory, electricFleet, chargingInfrastructure);
					}
				});

		bindModal(ScheduleTimingUpdater.class).toProvider(modalProvider(
				getter -> new ScheduleTimingUpdater(getter.get(MobsimTimer.class),
						new ETaxiStayTaskEndTimeCalculator(taxiCfg), DriveTaskUpdater.NOOP))).asEagerSingleton();

		bindModal(VrpAgentLogic.DynActionCreator.class).toProvider(
				new ModalProviders.AbstractProvider<>(taxiCfg.getMode(), DvrpModes::mode) {
					@Inject
					private MobsimTimer timer;

					@Inject
					private DvrpConfigGroup dvrpCfg;

					@Override
					public ETaxiActionCreator get() {
						return new ETaxiActionCreator(
								new TaxiActionCreator(getModalInstance(PassengerHandler.class), taxiCfg, timer, dvrpCfg));
					}
				}).asEagerSingleton();

		addModalQSimComponentBinding().toProvider(modalProvider(
				getter -> new TaxiSimulationConsistencyChecker(getter.getModal(TaxiEventSequenceCollector.class),
						taxiCfg)));

		addModalQSimComponentBinding().toProvider(modalProvider(
				getter -> new SocAwareSchedulingSummaryReporter(
						(SocAwareETaxiScheduler)getter.getModal(ETaxiScheduler.class))));

		bindModal(VrpOptimizer.class).to(modalKey(TaxiOptimizer.class));
	}
}
