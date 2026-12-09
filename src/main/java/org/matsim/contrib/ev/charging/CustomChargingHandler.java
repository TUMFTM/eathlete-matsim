/* *********************************************************************** *
 * project: org.matsim.*
 *                                                                         *
 * *********************************************************************** *
 *                                                                         *
 * copyright       : (C) 2024 by the members listed in the COPYING,        *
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
 * *********************************************************************** */

package org.matsim.contrib.ev.charging;

import org.matsim.contrib.ev.EvConfigGroup;
import org.matsim.contrib.ev.infrastructure.Charger;
import org.matsim.contrib.ev.infrastructure.ChargingInfrastructure;
import org.matsim.core.mobsim.framework.events.MobsimAfterSimStepEvent;
import org.matsim.core.mobsim.framework.listeners.MobsimAfterSimStepListener;
import org.matsim.core.config.groups.QSimConfigGroup;

import com.google.inject.Inject;

/**
 * A custom ChargingHandler that properly handles the relationship between
 * qsim timeStepSize and chargeTimeStep.
 *
 * The default MATSim ChargingHandler has a condition:
 *   (e.getSimulationTime() + 1) % chargeTimeStep == 0
 *
 * This fails when chargeTimeStep equals timeStepSize because:
 * - At time=0: (0+1) % 60 = 1 (no charging)
 * - At time=60: (60+1) % 60 = 1 (no charging)
 *
 * This implementation fixes the condition to properly trigger charging
 * at the expected intervals.
 */
public class CustomChargingHandler extends ChargingHandler implements MobsimAfterSimStepListener {

	private final Iterable<Charger> chargers;
	private final int chargeTimeStep;
	private final int qsimTimeStep;

	@Inject
	CustomChargingHandler(ChargingInfrastructure chargingInfrastructure, EvConfigGroup evConfig,
			QSimConfigGroup qsimConfig) {
		super(chargingInfrastructure, evConfig);
		this.chargers = chargingInfrastructure.getChargers().values();
		this.chargeTimeStep = evConfig.getChargeTimeStep();
		this.qsimTimeStep = (int)qsimConfig.getTimeStepSize();

		System.out.println("[CustomChargingHandler] Initialized with:");
		System.out.println("  chargeTimeStep: " + chargeTimeStep + " s");
		System.out.println("  qsimTimeStep: " + qsimTimeStep + " s");

		if (chargeTimeStep < qsimTimeStep) {
			System.err.println("[CustomChargingHandler] WARNING: chargeTimeStep (" + chargeTimeStep
					+ ") is smaller than qsimTimeStep (" + qsimTimeStep
					+ "). Charging will only happen every " + qsimTimeStep + " seconds.");
		}
	}

	@Override
	public void notifyMobsimAfterSimStep(@SuppressWarnings("rawtypes") MobsimAfterSimStepEvent e) {
		double simTime = e.getSimulationTime();

		// Trigger charging when we cross a chargeTimeStep boundary.
		if ((simTime + qsimTimeStep) % chargeTimeStep == 0 || simTime % chargeTimeStep == 0) {
			double chargePeriod = chargeTimeStep;
			for (Charger c : chargers) {
				c.getLogic().chargeVehicles(chargePeriod, simTime);
			}
		}
	}
}
