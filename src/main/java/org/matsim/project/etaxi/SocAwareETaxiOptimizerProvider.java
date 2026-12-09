package org.matsim.project.etaxi;

import org.matsim.api.core.v01.network.Network;
import org.matsim.contrib.common.zones.ZoneSystem;
import org.matsim.contrib.common.zones.ZoneSystemUtils;
import org.matsim.contrib.dvrp.fleet.Fleet;
import org.matsim.contrib.dvrp.schedule.ScheduleTimingUpdater;
import org.matsim.contrib.etaxi.optimizer.ETaxiOptimizerProvider;
import org.matsim.contrib.etaxi.optimizer.rules.RuleBasedETaxiOptimizerParams;
import org.matsim.contrib.etaxi.optimizer.rules.RuleBasedETaxiOptimizer;
import org.matsim.contrib.ev.infrastructure.ChargingInfrastructure;
import org.matsim.contrib.taxi.optimizer.BestDispatchFinder;
import org.matsim.contrib.taxi.optimizer.TaxiOptimizer;
import org.matsim.contrib.taxi.optimizer.rules.IdleTaxiZonalRegistry;
import org.matsim.contrib.taxi.optimizer.rules.RuleBasedTaxiOptimizerParams;
import org.matsim.contrib.taxi.optimizer.rules.UnplannedRequestZonalRegistry;
import org.matsim.contrib.taxi.optimizer.rules.ZonalRegisters;
import org.matsim.contrib.taxi.run.TaxiConfigGroup;
import org.matsim.core.api.experimental.events.EventsManager;
import org.matsim.core.config.Config;
import org.matsim.core.mobsim.framework.MobsimTimer;
import org.matsim.core.router.util.TravelDisutility;
import org.matsim.core.router.util.TravelTime;

import com.google.inject.Provider;

public class SocAwareETaxiOptimizerProvider implements Provider<TaxiOptimizer> {
	private final EventsManager eventsManager;
	private final TaxiConfigGroup taxiCfg;
	private final Fleet fleet;
	private final Network network;
	private final MobsimTimer timer;
	private final TravelTime travelTime;
	private final TravelDisutility travelDisutility;
	private final SocAwareETaxiScheduler eScheduler;
	private final ScheduleTimingUpdater scheduleTimingUpdater;
	private final ChargingInfrastructure chargingInfrastructure;
	private final Config config;

	public SocAwareETaxiOptimizerProvider(EventsManager eventsManager, TaxiConfigGroup taxiCfg, Fleet fleet,
			Network network, MobsimTimer timer, TravelTime travelTime, TravelDisutility travelDisutility,
			SocAwareETaxiScheduler eScheduler, ScheduleTimingUpdater scheduleTimingUpdater,
			ChargingInfrastructure chargingInfrastructure, Config config) {
		this.eventsManager = eventsManager;
		this.taxiCfg = taxiCfg;
		this.fleet = fleet;
		this.network = network;
		this.timer = timer;
		this.travelTime = travelTime;
		this.travelDisutility = travelDisutility;
		this.eScheduler = eScheduler;
		this.scheduleTimingUpdater = scheduleTimingUpdater;
		this.chargingInfrastructure = chargingInfrastructure;
		this.config = config;
	}

	@Override
	public TaxiOptimizer get() {
		if (taxiCfg.getTaxiOptimizerParams().getName().equals(RuleBasedETaxiOptimizerParams.SET_NAME)) {
			RuleBasedETaxiOptimizerParams optimizerParams = (RuleBasedETaxiOptimizerParams)taxiCfg.getTaxiOptimizerParams();
			ZonalRegisters zonalRegisters = createZonalRegisters(optimizerParams.getRuleBasedTaxiOptimizerParams());
			BestDispatchFinder dispatchFinder = new BestDispatchFinder(eScheduler.getScheduleInquiry(), network, timer,
					travelTime, travelDisutility);
			SocAwareRuleBasedRequestInserter requestInserter = new SocAwareRuleBasedRequestInserter(eScheduler, timer,
					dispatchFinder, optimizerParams.getRuleBasedTaxiOptimizerParams(), zonalRegisters);

			return new RuleBasedETaxiOptimizer(eventsManager, taxiCfg, fleet, eScheduler, scheduleTimingUpdater,
					chargingInfrastructure, zonalRegisters, dispatchFinder, requestInserter);
		}

		return new ETaxiOptimizerProvider(eventsManager, taxiCfg, fleet, network, timer, travelTime,
				travelDisutility, eScheduler, scheduleTimingUpdater, chargingInfrastructure, config).get();
	}

	private ZonalRegisters createZonalRegisters(RuleBasedTaxiOptimizerParams params) {
		ZoneSystem zoneSystem = ZoneSystemUtils.createZoneSystem(config.getContext(), network,
				params.getZoneSystemParams(), config.global().getCoordinateSystem(), zone -> true);
		IdleTaxiZonalRegistry idleTaxiRegistry = new IdleTaxiZonalRegistry(zoneSystem,
				eScheduler.getScheduleInquiry());
		UnplannedRequestZonalRegistry unplannedRequestRegistry = new UnplannedRequestZonalRegistry(zoneSystem);
		return new ZonalRegisters(idleTaxiRegistry, unplannedRequestRegistry);
	}
}
