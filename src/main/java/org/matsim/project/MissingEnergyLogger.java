package org.matsim.project;

import org.matsim.contrib.ev.discharging.MissingEnergyEvent;
import org.matsim.contrib.ev.discharging.MissingEnergyEventHandler;
import org.matsim.contrib.ev.fleet.ElectricFleet;
import org.matsim.contrib.ev.fleet.ElectricVehicle;
import org.matsim.core.events.MobsimScopeEventHandler;

import com.google.inject.Inject;

public class MissingEnergyLogger implements MissingEnergyEventHandler, MobsimScopeEventHandler {
	private final ElectricFleet electricFleet;

	@Inject
	public MissingEnergyLogger(ElectricFleet electricFleet) {
		this.electricFleet = electricFleet;
	}

	@Override
	public void handleEvent(MissingEnergyEvent event) {
		ElectricVehicle ev = electricFleet.getElectricVehicles().get(event.getVehicleId());
		String socInfo = "";
		if (ev != null) {
			var battery = ev.getBattery();
			socInfo = " charge=" + battery.getCharge()
					+ " soc=" + battery.getSoc()
					+ " capacity=" + battery.getCapacity();
		}
		System.err.println("[MissingEnergy] time=" + event.getTime()
				+ " vehicle=" + event.getVehicleId()
				+ " link=" + event.getLinkId()
				+ " energy=" + event.getEnergy()
				+ socInfo);
	}
}
