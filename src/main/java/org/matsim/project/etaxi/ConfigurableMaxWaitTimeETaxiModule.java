/*
 * *********************************************************************** *
 * project: org.matsim.*
 * *********************************************************************** *
 *                                                                         *
 * copyright       : (C) 2019 by the members listed in the COPYING,        *
 *                   LICENSE and WARRANTY file.                            *
 * email           : info at matsim dot org                                *
 *                                                                         *
 * *********************************************************************** *
 *                                                                         *
 *   This program is free software; you can redistribute it and/or modify  *
 *   it under the terms of the GNU General Public License as published by  *
 *   the Free Software Foundation; either version 2 of the License, or     *
 *   (at your option) any later version.                                   *
 *   See also COPYING, LICENSE and WARRANTY file                           *
 *                                                                         *
 * *********************************************************************** *
 */

package org.matsim.project.etaxi;

import org.matsim.contrib.drt.fare.DrtFareParams;
import org.matsim.contrib.drt.optimizer.constraints.DrtOptimizationConstraintsSetImpl;
import org.matsim.contrib.drt.run.DrtConfigGroup;
import org.matsim.contrib.drt.run.DrtModeModule;
import org.matsim.contrib.drt.run.DrtModeQSimModule;
import org.matsim.contrib.etaxi.optimizer.ETaxiModeOptimizerQSimModule;
import org.matsim.contrib.etaxi.optimizer.rules.RuleBasedETaxiOptimizerParams;
import org.matsim.contrib.taxi.analysis.TaxiModeAnalysisModule;
import org.matsim.contrib.taxi.run.MultiModeTaxiConfigGroup;
import org.matsim.contrib.taxi.run.TaxiConfigGroup;
import org.matsim.core.controler.AbstractModule;

import com.google.inject.Inject;

/**
 * Uses a configurable maxWaitTime param from the taxi config (maxWaitTime, seconds).
 */
public final class ConfigurableMaxWaitTimeETaxiModule extends AbstractModule {
	private static final double DEFAULT_MAX_WAIT_TIME = 3600;
	private static final String MAX_WAIT_TIME_PARAM = "maxWaitTime";

	@Inject
	private MultiModeTaxiConfigGroup multiModeTaxiCfg;

	@Override
	public void install() {
		for (TaxiConfigGroup taxiCfg : multiModeTaxiCfg.getModalElements()) {
			var drtCfg = convertTaxiToDrtCfg(taxiCfg);
			install(new DrtModeModule(drtCfg));
			if (taxiCfg.getTaxiOptimizerParams() instanceof RuleBasedETaxiOptimizerParams) {
				installQSimModule(new DrtModeQSimModule(drtCfg, new SocAwareETaxiModeOptimizerQSimModule(taxiCfg)));
			} else {
				installQSimModule(new DrtModeQSimModule(drtCfg, new ETaxiModeOptimizerQSimModule(taxiCfg)));
			}
			install(new TaxiModeAnalysisModule(taxiCfg));
		}
	}

	private static DrtConfigGroup convertTaxiToDrtCfg(TaxiConfigGroup taxiCfg) {
		// Taxi specific settings, not applicable directly to DRT:
		// - destinationKnown
		// - vehicleDiversion
		// - onlineVehicleTracker
		// - breakSimulationIfNotAllRequestsServed
		// - taxiOptimizerParams

		var drtCfg = new DrtConfigGroup();

		drtCfg.setMode(taxiCfg.getMode());
		drtCfg.setUseModeFilteredSubnetwork(taxiCfg.useModeFilteredSubnetwork);
		drtCfg.setStopDuration(Double.NaN); // used only inside the DRT optimiser

		// Taxi optimisers do not reject, so time constraints are only used for routing plans (DrtRouteCreator).
		DrtOptimizationConstraintsSetImpl defaultConstraintsSet =
				drtCfg.addOrGetDrtOptimizationConstraintsParams()
						.addOrGetDefaultDrtOptimizationConstraintsSet();
		defaultConstraintsSet.maxWaitTime = readMaxWaitTime(taxiCfg);
		defaultConstraintsSet.maxTravelTimeAlpha = 2;
		defaultConstraintsSet.maxTravelTimeBeta = 3600;
		defaultConstraintsSet.maxAbsoluteDetour = Double.MAX_VALUE;

		defaultConstraintsSet.rejectRequestIfMaxWaitOrTravelTimeViolated = false;
		drtCfg.setChangeStartLinkToLastLinkInSchedule(taxiCfg.changeStartLinkToLastLinkInSchedule);
		drtCfg.setIdleVehiclesReturnToDepots(false);
		drtCfg.setOperationalScheme(DrtConfigGroup.OperationalScheme.door2door);
		defaultConstraintsSet.maxWalkDistance = Double.MAX_VALUE;
		drtCfg.setVehiclesFile(taxiCfg.taxisFile);
		drtCfg.setTransitStopFile(null);
		drtCfg.setDrtServiceAreaShapeFile(null);
		drtCfg.setPlotDetailedCustomerStats(taxiCfg.detailedStats || taxiCfg.timeProfiles);
		drtCfg.setNumberOfThreads(taxiCfg.numberOfThreads);
		drtCfg.setStoreUnsharedPath(false);

		taxiCfg.getTaxiFareParams().ifPresent(taxiFareParams -> {
			var drtFareParams = new DrtFareParams();
			drtFareParams.setBaseFare(taxiFareParams.getBasefare());
			drtFareParams.setDistanceFare_m(taxiFareParams.getDistanceFare_m());
			drtFareParams.setTimeFare_h(taxiFareParams.getTimeFare_h());
			drtFareParams.setDailySubscriptionFee(taxiFareParams.getDailySubscriptionFee());
			drtFareParams.setMinFarePerTrip(taxiFareParams.getMinFarePerTrip());
			drtCfg.addParameterSet(drtFareParams);
		});

		return drtCfg;
	}

	private static double readMaxWaitTime(TaxiConfigGroup taxiCfg) {
		if (!Double.isNaN(taxiCfg.maxWaitTime)) {
			return taxiCfg.maxWaitTime;
		}

		String raw = taxiCfg.getParams().get(MAX_WAIT_TIME_PARAM);
		if (raw == null || raw.isBlank()) {
			return DEFAULT_MAX_WAIT_TIME;
		}

		try {
			double value = Double.parseDouble(raw);
			return value > 0 ? value : DEFAULT_MAX_WAIT_TIME;
		} catch (NumberFormatException e) {
			return DEFAULT_MAX_WAIT_TIME;
		}
	}
}
