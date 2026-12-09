package org.matsim.project;

import java.util.Set;

import org.junit.jupiter.api.Test;
import org.matsim.api.core.v01.Coord;
import org.matsim.api.core.v01.Id;
import org.matsim.api.core.v01.Scenario;
import org.matsim.api.core.v01.TransportMode;
import org.matsim.api.core.v01.network.Link;
import org.matsim.api.core.v01.network.Node;
import org.matsim.api.core.v01.population.Leg;
import org.matsim.core.config.ConfigUtils;
import org.matsim.core.router.DefaultRoutingRequest;
import org.matsim.core.scenario.ScenarioUtils;
import org.matsim.facilities.FacilitiesUtils;

import static org.junit.jupiter.api.Assertions.assertEquals;

class WalkRoutingModuleTest {
	private final Scenario scenario = ScenarioUtils.createScenario(ConfigUtils.createConfig());

	@Test
	void usesWalkOriginValues() {
		assertLeg(link("origin", true, 1000, 4), link("destination", false, 60, 1), 1000, 250);
	}

	@Test
	void usesWalkDestinationValues() {
		assertLeg(link("origin", false, 60, 1), link("destination", true, 600, 2), 600, 300);
	}

	@Test
	void sumsBothWalkLinksAndPreservesFractionalSeconds() {
		assertLeg(link("origin", true, 101, 2), link("destination", true, 60, 4), 161, 65.5);
	}

	@Test
	void countsIdenticalWalkLinkOnce() {
		Link same = link("same", true, 100, 2);
		assertLeg(same, same, 100, 50);
	}

	@Test
	void ignoresNonWalkLinks() {
		assertLeg(link("origin", false, 60, 1), link("destination", false, 60, 1), 0, 0);
	}

	@Test
	void usesScenarioConnectorValuesRegardlessOfCoordinates() {
		assertLeg(link("DEE0B-DE-ST-009081", true, 47108.42399999999, 4.838580936729662),
				link("destination", false, 60, 1), 47108.424, 9736);
	}

	private Link link(String id, boolean walk, double distance, double speed) {
		var network = scenario.getNetwork();
		var factory = network.getFactory();
		Node from = factory.createNode(Id.createNodeId(id + "-from"), new Coord(0, 0));
		Node to = factory.createNode(Id.createNodeId(id + "-to"), new Coord(1000000, 1000000));
		network.addNode(from);
		network.addNode(to);
		Link link = factory.createLink(Id.createLinkId(id), from, to);
		link.setLength(distance);
		link.setFreespeed(speed);
		link.setAllowedModes(walk ? Set.of(TransportMode.walk) : Set.of(TransportMode.taxi, TransportMode.car));
		network.addLink(link);
		return link;
	}

	private void assertLeg(Link from, Link to, double distance, double travelTime) {
		var factory = scenario.getPopulation().getFactory();
		var origin = factory.createActivityFromLinkId("origin", from.getId());
		var destination = factory.createActivityFromLinkId("destination", to.getId());
		origin.setCoord(new Coord(0, 0));
		destination.setCoord(new Coord(10000000, 10000000));
		var request = DefaultRoutingRequest.of(FacilitiesUtils.wrapActivity(origin),
				FacilitiesUtils.wrapActivity(destination), 123, factory.createPerson(Id.createPersonId("test")),
				origin.getAttributes());
		var result = new WalkRoutingModule.LinkValuesRouter(scenario).calcRoute(request);
		assertEquals(1, result.size());
		Leg leg = (Leg) result.getFirst();
		assertEquals(TransportMode.walk, leg.getMode());
		assertEquals(123, leg.getDepartureTime().seconds(), 1e-9);
		assertEquals(travelTime, leg.getTravelTime().seconds(), 1e-9);
		assertEquals(travelTime, leg.getRoute().getTravelTime().seconds(), 1e-9);
		assertEquals(distance, leg.getRoute().getDistance(), 1e-9);
		assertEquals(from.getId(), leg.getRoute().getStartLinkId());
		assertEquals(to.getId(), leg.getRoute().getEndLinkId());
	}
}
