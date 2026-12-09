/* *********************************************************************** *
 * project: org.matsim.*
 *                                                                         *
 * *********************************************************************** *
 *                                                                         *
 * copyright       : (C) 2016 by the members listed in the COPYING,        *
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

import static org.matsim.contrib.drt.run.DrtControlerCreator.createScenarioWithDrtRouteFactory;

import org.matsim.api.core.v01.Id;
import org.matsim.api.core.v01.Scenario;
import org.matsim.api.core.v01.network.Link;
import org.matsim.contrib.dvrp.run.DvrpConfigGroup;
import org.matsim.contrib.dvrp.run.DvrpModes;
import org.matsim.contrib.dvrp.run.DvrpModule;
import org.matsim.contrib.dvrp.run.DvrpQSimComponents;
import org.matsim.contrib.etaxi.run.ETaxiConfigGroups;
import org.matsim.contrib.etaxi.optimizer.assignment.AssignmentETaxiOptimizerParams;
import org.matsim.contrib.etaxi.optimizer.rules.RuleBasedETaxiOptimizerParams;
import org.matsim.contrib.ev.EvConfigGroup;
import org.matsim.contrib.ev.EvModule;
import org.matsim.contrib.ev.charging.ChargingHandler;
import org.matsim.contrib.ev.charging.ChargeUpToMaxSocStrategy;
import org.matsim.contrib.ev.charging.ChargingLogic;
import org.matsim.contrib.ev.charging.BatteryCharging;
import org.matsim.contrib.ev.charging.ChargingStrategy;
import org.matsim.contrib.ev.charging.ChargingWithQueueingAndAssignmentLogic;
import org.matsim.contrib.ev.charging.CustomChargingHandler;
import org.matsim.contrib.ev.temperature.TemperatureService;
import org.matsim.contrib.evrp.EvDvrpFleetQSimModule;
import org.matsim.contrib.taxi.run.MultiModeTaxiConfigGroup;
import org.matsim.contrib.taxi.run.TaxiConfigGroup;
import org.matsim.core.config.Config;
import org.matsim.core.config.ConfigUtils;
import org.matsim.core.controler.AbstractModule;
import org.matsim.core.controler.Controler;
import org.matsim.core.controler.OutputDirectoryHierarchy.OverwriteFileSetting;
import org.matsim.core.mobsim.qsim.AbstractQSimModule;
import org.matsim.core.scenario.ScenarioUtils;
import org.matsim.contrib.ev.discharging.DriveEnergyConsumption;
import org.matsim.contrib.ev.discharging.AuxEnergyConsumption;
import org.matsim.project.MissingEnergyLogger;
import org.matsim.project.etaxi.ConfigurableMaxWaitTimeETaxiModule;

import com.google.inject.Key;
import com.google.inject.Singleton;

/**
 * For a fair and consistent benchmarking of taxi dispatching algorithms we assume that link travel times are
 * deterministic. To simulate this property, we remove (1) all other traffic, and (2) link capacity constraints (e.g. by
 * increasing the capacities by 100+ times), as a result all vehicles move with the free-flow speed (which is the
 * effective speed).
 * <p>
 * </p>
 * To model the impact of traffic, we can use a time-variant network, where we specify different free-flow speeds for
 * each link over time. The default approach is to specify free-flow speeds in each time interval (usually 15 minutes).
 */
public class RunEAthlete {
	private static final double MAX_SOC = 1.0; // charge up to 100% SOC
	private static final double TEMPERATURE = 20; // oC
	
	// Default energy consumption values (kWh per period)
	// test: set to 0 to achieve the desired functionality that highway exit and entry are performed without energy consumption
	private static final double DEFAULT_LOADED_CONSUMPTION = 0; // 0.8;
	private static final double DEFAULT_UNLOADED_CONSUMPTION = 0; // 1;

	public static void main(String [] configUrl) {
		Config config = ConfigUtils.loadConfig(configUrl,
				new MultiModeTaxiConfigGroup(ETaxiConfigGroups::createWithCustomETaxiOptimizerParams),
				new DvrpConfigGroup(), new EvConfigGroup());
		config.controller().setOverwriteFileSetting(OverwriteFileSetting.overwriteExistingFiles);
		createControler(config).run();
	}

	public static Controler createControler(Config config) {
		config.controller().setDumpDataAtEnd(false);
		//config.controller().setWriteEventsInterval(0);
		//config.controller().setWritePlansInterval(0);
		config.controller().setCreateGraphs(false);
		// Trust prescribed walk travel times instead of imposing a coordinate-based minimum.
		config.qsim().setUsingTravelTimeCheckInTeleportation(false);
		alignSocCheckTimeStepWithQSim(config);
		alignEvChargeTimeStepWithQSim(config);

		Scenario scenario = createScenarioWithDrtRouteFactory(config);
		ScenarioUtils.loadScenario(scenario);

		Controler controler = new Controler(scenario);

		String mode = TaxiConfigGroup.getSingleModeTaxiConfig(config).getMode();

		// Install modules in order: first the core modules, then our overrides
		controler.addOverridingModule(new ConfigurableMaxWaitTimeETaxiModule());
		controler.addOverridingModule(new DvrpModule());
		controler.addOverridingModule(new EvModule());
		controler.addOverridingModule(new WalkRoutingModule());

		controler.addOverridingQSimModule(new EvDvrpFleetQSimModule(mode));
		// Register CarChargingHandler as a Mobsim-scope event handler so that it
		// can inject QSim-scoped ElectricFleet and ChargingInfrastructure and trigger
		// charging for conventional car EVs during pre-planned wait_for_charge activities.
		controler.addOverridingQSimModule(new AbstractQSimModule() {
			@Override
			protected void configureQSim() {
				bind(CarChargingHandler.class).in(Singleton.class);
				addMobsimScopeEventHandlerBinding().to(CarChargingHandler.class);
				addQSimComponentBinding(EvModule.EV_COMPONENT).to(CarChargingHandler.class);
				addMobsimScopeEventHandlerBinding().to(MissingEnergyLogger.class);
			}
		});
		
		// Override the default ChargingHandler with our custom implementation
		// that properly handles the qsim timestep size. We need to add this as a separate
		// QSim module after EvModule so it overrides the default binding.
		controler.addOverridingQSimModule(new AbstractQSimModule() {
			@Override
			protected void configureQSim() {
				// Rebind ChargingHandler to avoid double-charging when EV_COMPONENT is active.
				bind(ChargingHandler.class).to(CustomChargingHandler.class);
			}
		});

		// Configure QSim components to activate both DVRP and EV components
		controler.configureQSimComponents(DvrpQSimComponents.activateModes(mode));

		controler.addOverridingModule(new AbstractModule() {
			@Override
			public void install() {
				// Override ChargingLogic.Factory binding to use queueing with assignment logic
				bind(ChargingLogic.Factory.class).to(ChargingWithQueueingAndAssignmentLogic.Factory.class);
				
				// Bind BatteryCharging.Factory to use the charger's plug_power from the XML file
				// This ensures the specified charger power is actually used during simulation
				// The default FixedSpeedCharging caps power at min(battery_maxPower, plug_power)
				// Our ChargerPowerBasedCharging always returns exactly the charger's plug_power
				bind(BatteryCharging.Factory.class).toInstance(ChargerPowerBasedCharging::new);
				
				bind(Key.get(ChargingStrategy.Factory.class, DvrpModes.mode(mode))).toInstance(new ChargeUpToMaxSocStrategy.Factory(MAX_SOC));
				bind(TemperatureService.class).toInstance(linkId -> TEMPERATURE);
				
			// Network-based energy consumption configuration
				// Create the shared factory (used for both taxis and cars).
				// It reads the "energyConsumptionType" attribute from each vehicle type:
				//   "loaded"   → uses energy_consumption_loaded link attribute
				//   "unloaded" → uses energy_consumption_unloaded link attribute
				//   (absent)   → dynamic load state for taxis (managed by NetworkBasedTaxiLoadStateTracker)
				NetworkBasedEnergyConsumption.Factory energyConsumptionFactory = new NetworkBasedEnergyConsumption.Factory(
						scenario.getNetwork(),
						scenario.getVehicles(),
						DEFAULT_LOADED_CONSUMPTION,
						DEFAULT_UNLOADED_CONSUMPTION);

				// The taxi load state tracker uses the factory to get per-vehicle instances
				// and update their load state when passengers enter/leave.
				NetworkBasedTaxiLoadStateTracker loadStateTracker = new NetworkBasedTaxiLoadStateTracker(
						energyConsumptionFactory, scenario.getVehicles());

				// Bind the factory for taxi mode (annotated binding – used by the DVRP/ETaxi stack)
				bind(Key.get(DriveEnergyConsumption.Factory.class, DvrpModes.mode(mode))).toInstance(energyConsumptionFactory);

				// Bind the factory for car mode (unannotated binding – used by private-car EVs)
				bind(DriveEnergyConsumption.Factory.class).toInstance(energyConsumptionFactory);

				// Add event handler for tracking taxi load states
				addEventHandlerBinding().toInstance(loadStateTracker);

				// Disable auxiliary energy consumption by binding to a zero-consumption implementation
				// This prevents the ~1 kW (1000 J/s) auxiliary load that causes missing_energy events
				// on charger approach links that have zero drivetrain consumption
				bind(AuxEnergyConsumption.Factory.class).toInstance(ev -> new AuxEnergyConsumption() {
					@Override
					public double calcEnergyConsumption(double duration, double temperature, Id<Link> linkId) {
						return 0;
					}
				});

				System.out.println("Network-based energy consumption enabled for taxis and cars");
				System.out.println("Reading energy consumption from link attributes:");
				System.out.println("  energy_consumption_loaded  (J per link) – used when vehicle is loaded");
				System.out.println("  energy_consumption_unloaded (J per link) – used when vehicle is unloaded");
				System.out.println("Taxis: load state is dynamic based on passenger occupancy");
				System.out.println("Cars: load state is fixed per vehicle type (energyConsumptionType attribute)");
			}
		});


		return controler;
	}

	private static void alignSocCheckTimeStepWithQSim(Config config) {
		int qsimTimeStep = (int)Math.round(config.qsim().getTimeStepSize());
		for (TaxiConfigGroup taxiCfg : MultiModeTaxiConfigGroup.get(config).getModalElements()) {
			if (taxiCfg.getTaxiOptimizerParams() instanceof RuleBasedETaxiOptimizerParams) {
				RuleBasedETaxiOptimizerParams params = (RuleBasedETaxiOptimizerParams)taxiCfg.getTaxiOptimizerParams();
				params.setSocCheckTimeStep(qsimTimeStep);
				System.out.println("[SocAwareETaxi] socCheckTimeStep aligned with qsim timeStepSize (" + qsimTimeStep
						+ " s) for mode " + taxiCfg.getMode());
			} else if (taxiCfg.getTaxiOptimizerParams() instanceof AssignmentETaxiOptimizerParams) {
				AssignmentETaxiOptimizerParams params = (AssignmentETaxiOptimizerParams)taxiCfg.getTaxiOptimizerParams();
				params.setSocCheckTimeStep(qsimTimeStep);
				System.out.println("[SocAwareETaxi] socCheckTimeStep aligned with qsim timeStepSize (" + qsimTimeStep
						+ " s) for mode " + taxiCfg.getMode());
			}
		}
	}

	private static void alignEvChargeTimeStepWithQSim(Config config) {
		int qsimTimeStep = (int)Math.round(config.qsim().getTimeStepSize());
		EvConfigGroup evConfig = ConfigUtils.addOrGetModule(config, EvConfigGroup.class);
		evConfig.setChargeTimeStep(qsimTimeStep);
		// Keep MATSim's charging-interaction enforcement disabled because this scenario
		// uses custom wait_for_charge activities (not " charging interaction").
		// Queue-wait enforcement for wait_for_charge is handled in CarChargingHandler.
		evConfig.setEnforceChargingInteractionDuration(false);
		System.out.println("[EV] chargeTimeStep aligned with qsim timeStepSize (" + qsimTimeStep + " s)");
		System.out.println("[EV] enforceChargingInteractionDuration disabled (custom wait_for_charge enforcement active)");
	}
}
