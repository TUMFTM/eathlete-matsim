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

import static org.matsim.contrib.ev.EvUnits.kWh_to_J;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import org.matsim.api.core.v01.Id;
import org.matsim.api.core.v01.Scenario;
import org.matsim.api.core.v01.events.ActivityEndEvent;
import org.matsim.api.core.v01.events.ActivityStartEvent;
import org.matsim.api.core.v01.events.handler.ActivityEndEventHandler;
import org.matsim.api.core.v01.events.handler.ActivityStartEventHandler;
import org.matsim.api.core.v01.network.Link;
import org.matsim.api.core.v01.network.Network;
import org.matsim.api.core.v01.population.Activity;
import org.matsim.api.core.v01.population.Leg;
import org.matsim.api.core.v01.population.Person;
import org.matsim.api.core.v01.population.PlanElement;
import org.matsim.api.core.v01.population.Population;
import org.matsim.contrib.ev.EvConfigGroup;
import org.matsim.contrib.ev.charging.ChargingListener;
import org.matsim.contrib.ev.charging.ChargingLogic;
import org.matsim.contrib.ev.charging.PlannedStopChargingStrategy;
import org.matsim.contrib.ev.fleet.ElectricFleet;
import org.matsim.contrib.ev.fleet.ElectricVehicle;
import org.matsim.contrib.ev.infrastructure.Charger;
import org.matsim.contrib.ev.infrastructure.ChargingInfrastructure;
import org.matsim.core.events.MobsimScopeEventHandler;
import org.matsim.core.mobsim.framework.MobsimAgent;
import org.matsim.core.mobsim.framework.events.MobsimBeforeSimStepEvent;
import org.matsim.core.mobsim.framework.listeners.MobsimBeforeSimStepListener;
import org.matsim.core.mobsim.qsim.QSim;
import org.matsim.core.mobsim.qsim.agents.WithinDayAgentUtils;
import org.matsim.core.population.routes.NetworkRoute;
import org.matsim.vehicles.Vehicle;

import com.google.inject.Inject;

/**
 * Handles EV charging for private-car drivers during {@value #WAIT_FOR_CHARGE_ACTIVITY} activities.
 *
 * Behavior:
 * - vehicles request a plug only below the next leg's energy target, including the arrival reserve
 * - energy delivery ends at the target, and the plug is released at departure
 * - departure requires both the target and the activity's planned duration
 */
public class CarChargingHandler implements ActivityStartEventHandler, ActivityEndEventHandler,
		MobsimBeforeSimStepListener, MobsimScopeEventHandler {
	public static final String WAIT_FOR_CHARGE_ACTIVITY = "wait_for_charge";

	private static final double SOC_EPSILON = 1e-6;
	private static final String COMPLETION_HIGHWAY_ENERGY_KWH = "completionHighwayEnergyKwh";
	private static final double MIN_SPEED_MPS = 1e-3;

	private final ElectricFleet electricFleet;
	private final Scenario scenario;
	private final Population population;
	private final Network network;
	private final double minArrivalSoc;
	private final Map<Id<Link>, Charger> chargersByLink;
	private final Map<Id<Vehicle>, ChargingSession> sessionsByVehicle = new ConcurrentHashMap<>();
	private final Map<Id<Person>, Integer> lastMatchedActivityIndexByPerson = new ConcurrentHashMap<>();

	@Inject
	public CarChargingHandler(ElectricFleet electricFleet, ChargingInfrastructure chargingInfrastructure,
			Scenario scenario, EvConfigGroup chargingConfig) {
		this.minArrivalSoc = chargingConfig.getMinArrivalSoc();
		this.electricFleet = electricFleet;
		this.scenario = scenario;
		this.population = scenario.getPopulation();
		this.network = scenario.getNetwork();

		chargersByLink = new HashMap<>();
		for (Charger charger : chargingInfrastructure.getChargers().values()) {
			chargersByLink.put(charger.getLink().getId(), charger);
		}
		System.out.println("[CarChargingHandler] Initialised with " + chargersByLink.size() + " charging station(s).");
	}

	@Override
	public void handleEvent(ActivityStartEvent event) {
		if (!WAIT_FOR_CHARGE_ACTIVITY.equals(event.getActType())) {
			return;
		}

		ElectricVehicle ev = getElectricVehicle(event.getPersonId().toString());
		if (ev == null) {
			return;
		}

		Charger charger = chargersByLink.get(event.getLinkId());
		if (charger == null) {
			System.err.println("[CarChargingHandler] WARNING: no charger found at link " + event.getLinkId()
					+ " for vehicle " + ev.getId() + " - charging skipped for this stop.");
			return;
		}

		double nextLegRequiredEnergy = estimateRequiredEnergyForNextLeg(event.getPersonId(), event.getLinkId(), ev);
		boolean needsCharging = !isSocSufficientForNextLeg(ev, nextLegRequiredEnergy);
		var session = new ChargingSession(event.getPersonId(), charger, nextLegRequiredEnergy,
				needsCharging ? Double.NaN : event.getTime());
		sessionsByVehicle.put(ev.getId(), session);
		if (needsCharging) {
			var strategy = new PlannedStopChargingStrategy(charger.getSpecification(), ev, nextLegRequiredEnergy);
			charger.getLogic().addVehicle(ev, strategy, session, event.getTime());
		}
	}

	@Override
	public void handleEvent(ActivityEndEvent event) {
		if (!WAIT_FOR_CHARGE_ACTIVITY.equals(event.getActType())) {
			return;
		}

		ElectricVehicle ev = getElectricVehicle(event.getPersonId().toString());
		if (ev == null) {
			return;
		}

		ChargingSession session = sessionsByVehicle.remove(ev.getId());
		if (session != null) {
			removeVehicleIfRegistered(session.charger, ev, event.getTime());
		} else {
			Charger charger = chargersByLink.get(event.getLinkId());
			if (charger != null) {
				removeVehicleIfRegistered(charger, ev, event.getTime());
			}
		}
	}

	@Override
	public void notifyMobsimBeforeSimStep(MobsimBeforeSimStepEvent event) {
		QSim qSim = (QSim)event.getQueueSimulation();

		double now = event.getSimulationTime();

		for (Map.Entry<Id<Vehicle>, ChargingSession> sessionEntry : sessionsByVehicle.entrySet()) {
			Id<Vehicle> vehicleId = sessionEntry.getKey();
			ChargingSession session = sessionEntry.getValue();
			MobsimAgent agent = qSim.getAgents().get(session.personId);
			Activity activity = getCurrentWaitActivity(agent);

			if (activity == null) {
				sessionsByVehicle.remove(vehicleId);
				continue;
			}

			ElectricVehicle ev = electricFleet.getElectricVehicles().get(vehicleId);
			if (ev == null) {
				sessionsByVehicle.remove(vehicleId);
				continue;
			}

			if (Double.isNaN(session.stopDuration)) {
				session.stopDuration = activity.getMaximumDuration().orElse(0);
				rescheduleWaitActivity(activity, Double.MAX_VALUE, agent, qSim);
			}

			if (now >= session.stopStartTime + session.stopDuration
					&& isSocSufficientForNextLeg(ev, session.requiredEnergyForNextLeg)) {
				removeVehicleIfRegistered(session.charger, ev, now);
				rescheduleWaitActivity(activity, now, agent, qSim);
				sessionsByVehicle.remove(vehicleId);
			}
		}
	}

	private boolean isSocSufficientForNextLeg(ElectricVehicle ev, double requiredEnergyForNextLeg) {
		return ev.getBattery().getCharge() + SOC_EPSILON >= requiredEnergyForNextLeg;
	}

	private double estimateRequiredEnergyForNextLeg(Id<Person> personId, Id<Link> waitLinkId, ElectricVehicle ev) {
		Person person = population.getPersons().get(personId);
		if (person == null || person.getSelectedPlan() == null) {
			return 0;
		}

		List<PlanElement> planElements = person.getSelectedPlan().getPlanElements();
		int currentActivityIndex = findCurrentWaitActivityIndex(personId, planElements, waitLinkId);
		if (currentActivityIndex < 0) {
			return 0;
		}

		for (int i = currentActivityIndex + 1; i < planElements.size(); i++) {
			PlanElement planElement = planElements.get(i);
			if (planElement instanceof Leg leg) {
				double capacity = ev.getBattery().getCapacity();
				double demand = i + 1 < planElements.size() && planElements.get(i + 1) instanceof Activity destination
						&& "order_completion".equals(destination.getType())
						? completionEnergyDemand(ev, leg)
						: estimateLegEnergyDemand(ev, leg);
				return Math.min(capacity, demand + minArrivalSoc * capacity);
			}
		}

		return 0;
	}

	private double completionEnergyDemand(ElectricVehicle ev, Leg leg) {
		// The remaining highway drive is accounted for in postprocessing, not on the auxiliary link.
		Vehicle vehicle = scenario.getVehicles().getVehicles().get(ev.getId());
		Object value = vehicle == null ? null : vehicle.getAttributes().getAttribute(COMPLETION_HIGHWAY_ENERGY_KWH);
		if (value == null) {
			return estimateLegEnergyDemand(ev, leg);
		}
		if (value instanceof Number energy) {
			double joules = kWh_to_J(energy.doubleValue());
			if (Double.isFinite(joules) && joules >= 0) {
				return joules;
			}
		}
		throw new IllegalArgumentException("Invalid " + COMPLETION_HIGHWAY_ENERGY_KWH + " for vehicle "
				+ ev.getId() + ": " + value + " (expected a finite non-negative number in kWh)");
	}

	private int findCurrentWaitActivityIndex(Id<Person> personId, List<PlanElement> planElements, Id<Link> waitLinkId) {
		int fromIndex = Math.max(0, lastMatchedActivityIndexByPerson.getOrDefault(personId, -1) + 1);
		int index = findWaitActivityIndexFrom(planElements, fromIndex, waitLinkId);

		if (index < 0 && fromIndex > 0) {
			index = findWaitActivityIndexFrom(planElements, 0, waitLinkId);
		}

		if (index >= 0) {
			lastMatchedActivityIndexByPerson.put(personId, index);
		}

		return index;
	}

	private int findWaitActivityIndexFrom(List<PlanElement> planElements, int fromIndex, Id<Link> waitLinkId) {
		for (int i = fromIndex; i < planElements.size(); i++) {
			PlanElement planElement = planElements.get(i);
			if (!(planElement instanceof Activity activity)) {
				continue;
			}

			if (!WAIT_FOR_CHARGE_ACTIVITY.equals(activity.getType())) {
				continue;
			}

			Id<Link> activityLinkId = activity.getLinkId();
			if (activityLinkId == null || waitLinkId == null || activityLinkId.equals(waitLinkId)) {
				return i;
			}
		}
		return -1;
	}

	private double estimateLegEnergyDemand(ElectricVehicle ev, Leg leg) {
		if (!(leg.getRoute() instanceof NetworkRoute networkRoute)) {
			return 0;
		}

		double energy = 0;

		for (Id<Link> linkId : networkRoute.getLinkIds()) {
			energy += estimateLinkEnergyDemand(ev, linkId);
		}

		Id<Link> endLinkId = networkRoute.getEndLinkId();
		if (endLinkId != null) {
			energy += estimateLinkEnergyDemand(ev, endLinkId);
		}

		return Math.max(0, energy);
	}

	private double estimateLinkEnergyDemand(ElectricVehicle ev, Id<Link> linkId) {
		Link link = network.getLinks().get(linkId);
		if (link == null) {
			return 0;
		}

		double speed = Math.max(MIN_SPEED_MPS, link.getFreespeed());
		double travelTime = link.getLength() / speed;
		return Math.max(0, ev.getDriveEnergyConsumption().calcEnergyConsumption(link, travelTime, link.getLength()));
	}

	private void removeVehicleIfRegistered(Charger charger, ElectricVehicle ev, double time) {
		ChargingLogic chargingLogic = charger.getLogic();
		boolean registered = chargingLogic.getPluggedVehicles().stream().anyMatch(chargingVehicle -> chargingVehicle.ev().equals(ev))
				|| chargingLogic.getQueuedVehicles().stream().anyMatch(chargingVehicle -> chargingVehicle.ev().equals(ev));

		if (registered) {
			chargingLogic.removeVehicle(ev, time);
		}
	}

	private Activity getCurrentWaitActivity(MobsimAgent agent) {
		if (agent == null) {
			return null;
		}

		PlanElement currentPlanElement = WithinDayAgentUtils.getCurrentPlanElement(agent);
		if (currentPlanElement instanceof Activity activity && WAIT_FOR_CHARGE_ACTIVITY.equals(activity.getType())) {
			return activity;
		}
		return null;
	}

	private void rescheduleWaitActivity(Activity activity, double endTime, MobsimAgent agent, QSim qSim) {
		activity.setEndTime(endTime);
		WithinDayAgentUtils.resetCaches(agent);
		WithinDayAgentUtils.rescheduleActivityEnd(agent, qSim);
	}

	private ElectricVehicle getElectricVehicle(String personId) {
		Id<Vehicle> vehicleId = Id.createVehicleId(personId);
		return electricFleet.getElectricVehicles().get(vehicleId);
	}

	private static final class ChargingSession implements ChargingListener {
		private final Id<Person> personId;
		private final Charger charger;
		private final double requiredEnergyForNextLeg;
		private volatile double stopStartTime; // NaN until a charging truck plugs in.
		private double stopDuration = Double.NaN;

		private ChargingSession(Id<Person> personId, Charger charger, double requiredEnergyForNextLeg, double stopStartTime) {
			this.personId = personId;
			this.charger = charger;
			this.requiredEnergyForNextLeg = requiredEnergyForNextLeg;
			this.stopStartTime = stopStartTime;
		}

		@Override
		public void notifyChargingStarted(ElectricVehicle vehicle, double now) {
			stopStartTime = now;
		}
	}
}
