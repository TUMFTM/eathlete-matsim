package org.matsim.contrib.ev.charging;

import org.matsim.contrib.ev.fleet.ElectricVehicle;
import org.matsim.contrib.ev.infrastructure.ChargerSpecification;

/** Delivers energy to the departure target and leaves unplugging to the stop handler. */
public record PlannedStopChargingStrategy(ChargerSpecification charger, ElectricVehicle vehicle, double targetEnergy)
		implements ChargingStrategy {
	@Override
	public boolean isChargingCompleted() {
		// The stop handler disconnects the vehicle when it departs.
		return false;
	}

	@Override
	public double calcRemainingEnergyToCharge() {
		return Math.max(0, targetEnergy - vehicle.getBattery().getCharge());
	}

	@Override
	public double calcRemainingTimeToCharge() {
		return ((BatteryCharging) vehicle.getChargingPower()).calcChargingTime(charger, calcRemainingEnergyToCharge());
	}
}
