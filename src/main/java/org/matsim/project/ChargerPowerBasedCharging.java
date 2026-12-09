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

package org.matsim.project;

import org.matsim.contrib.ev.charging.BatteryCharging;
import org.matsim.contrib.ev.fleet.Battery;
import org.matsim.contrib.ev.fleet.ElectricVehicle;
import org.matsim.contrib.ev.infrastructure.ChargerSpecification;

/**
 * A BatteryCharging implementation that uses the charger's plug_power directly,
 * without capping based on vehicle battery capacity or charging speed factor.
 * 
 * This ensures that charging always happens at the power specified in the charger
 * configuration (plug_power attribute in the chargers XML file).
 */
public class ChargerPowerBasedCharging implements BatteryCharging {

    private final ElectricVehicle electricVehicle;

    public ChargerPowerBasedCharging(ElectricVehicle electricVehicle) {
        this.electricVehicle = electricVehicle;
    }

    @Override
    public double calcChargingPower(ChargerSpecification charger) {
        // Always return the charger's plug_power directly - no capping
        return charger.getPlugPower();
    }

    @Override
    public double calcEnergyCharged(ChargerSpecification charger, double chargingPeriod) {
        final Battery battery = electricVehicle.getBattery();
        double potentialEnergy = calcChargingPower(charger) * chargingPeriod;
        double remainingCapacity = battery.getCapacity() - battery.getCharge();
        return Math.min(potentialEnergy, remainingCapacity);
    }

    @Override
    public double calcChargingTime(ChargerSpecification charger, double energy) {
        return energy / calcChargingPower(charger);
    }
}