package org.matsim.project;

import java.util.List;
import java.util.Objects;

import com.google.inject.Inject;
import org.matsim.api.core.v01.Scenario;
import org.matsim.api.core.v01.TransportMode;
import org.matsim.api.core.v01.network.Link;
import org.matsim.api.core.v01.population.Leg;
import org.matsim.api.core.v01.population.PlanElement;
import org.matsim.api.core.v01.population.Route;
import org.matsim.core.controler.AbstractModule;
import org.matsim.core.router.RoutingModule;
import org.matsim.core.router.RoutingRequest;

/** Uses the supplied length and free speed of walk-enabled activity links. */
public final class WalkRoutingModule extends AbstractModule {

	@Override
	public void install() {
		addRoutingModuleBinding(TransportMode.walk).to(LinkValuesRouter.class);
	}

	static final class LinkValuesRouter implements RoutingModule {
		private final Scenario scenario;

		@Inject
		LinkValuesRouter(Scenario scenario) {
			this.scenario = scenario;
		}

		@Override
		public List<? extends PlanElement> calcRoute(RoutingRequest request) {
			Link from = Objects.requireNonNull(
					scenario.getNetwork().getLinks().get(request.getFromFacility().getLinkId()),
					"Walk origin must reference an existing network link");
			Link to = Objects.requireNonNull(
					scenario.getNetwork().getLinks().get(request.getToFacility().getLinkId()),
					"Walk destination must reference an existing network link");
			double distance = 0;
			double travelTime = 0;
			// Each walk-enabled endpoint contributes its full values, at most once.
			for (Link link : from.getId().equals(to.getId()) ? List.of(from) : List.of(from, to)) {
				if (link.getAllowedModes().contains(TransportMode.walk)) {
					distance += link.getLength();
					travelTime += link.getLength() / link.getFreespeed(request.getDepartureTime());
				}
			}
			Route route = scenario.getPopulation().getFactory().getRouteFactories()
					.createRoute(Route.class, from.getId(), to.getId());
			route.setDistance(distance);
			route.setTravelTime(travelTime);
			Leg leg = scenario.getPopulation().getFactory().createLeg(TransportMode.walk);
			leg.setRoute(route);
			leg.setDepartureTime(request.getDepartureTime());
			leg.setTravelTime(travelTime);
			return List.of(leg);
		}
	}
}
