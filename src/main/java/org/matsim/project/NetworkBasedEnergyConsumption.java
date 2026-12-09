package org.matsim.project;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;

import org.matsim.api.core.v01.Id;
import org.matsim.api.core.v01.network.Link;
import org.matsim.api.core.v01.network.Network;
import org.matsim.contrib.ev.discharging.DriveEnergyConsumption;
import org.matsim.contrib.ev.fleet.ElectricVehicle;
import org.matsim.vehicles.Vehicle;
import org.matsim.vehicles.VehicleType;
import org.matsim.vehicles.Vehicles;

/**
 * Energy consumption model that reads precomputed energy consumption values
 * directly from network link attributes. Supports different consumption values
 * for loaded (carrying passengers/cargo) and unloaded (empty) vehicles.
 *
 * For taxis: load state is determined dynamically via NetworkBasedTaxiLoadStateTracker.
 * For cars: load state is fixed per vehicle type via the "energyConsumptionType"
 * attribute in the vehicle type's engineInformation (value: "loaded" or "unloaded").
 * If the attribute is absent the model defaults to unloaded (preserving existing behaviour).
 *
 * Expected link attributes (in Joules):
 * - energy_consumption_loaded: Energy consumption in J for the entire link when loaded
 * - energy_consumption_unloaded: Energy consumption in J for the entire link when unloaded
 */
public class NetworkBasedEnergyConsumption implements DriveEnergyConsumption {
    private static final AtomicBoolean STATS_LOGGED = new AtomicBoolean();
    
    /**
     * Factory for creating NetworkBasedEnergyConsumption instances.
     *
     * For taxi vehicles (no "energyConsumptionType" attribute on the vehicle type):
     *   creates a per-vehicle instance with dynamic load state that can be updated
     *   by NetworkBasedTaxiLoadStateTracker.
     *
     * For car vehicles with an "energyConsumptionType" attribute on the vehicle type:
     *   creates a per-vehicle instance with the fixed load state taken from
     *   the attribute value ("loaded" → true, anything else → false / unloaded).
     */
    public static class Factory implements DriveEnergyConsumption.Factory {
        private final Network network;
        private final Vehicles vehicles;
        private final double defaultLoadedConsumption;
        private final double defaultUnloadedConsumption;
        private final Map<Id<Link>, Double> loadedConsumptions;
        private final Map<Id<Link>, Double> unloadedConsumptions;
        
        // Map of vehicle ID to consumption instance for taxis (dynamic load state)
        private final Map<Id<org.matsim.vehicles.Vehicle>, NetworkBasedEnergyConsumption> taxiInstances = new ConcurrentHashMap<>();
        
        public Factory(Network network, Vehicles vehicles,
                       double defaultLoadedConsumption, double defaultUnloadedConsumption) {
            this.network = network;
            this.vehicles = vehicles;
            this.defaultLoadedConsumption = defaultLoadedConsumption;
            this.defaultUnloadedConsumption = defaultUnloadedConsumption;
            this.loadedConsumptions = buildConsumptionMap(network, LOADED_CONSUMPTION_ATTRIBUTE);
            this.unloadedConsumptions = buildConsumptionMap(network, UNLOADED_CONSUMPTION_ATTRIBUTE);

            // Log statistics about energy consumption attributes
            logEnergyConsumptionStatistics();
        }

        /**
         * Returns the per-vehicle consumption instance for a taxi vehicle.
         * This allows NetworkBasedTaxiLoadStateTracker to update the load state.
         * 
         * @param vehicleId The vehicle ID
         * @return The NetworkBasedEnergyConsumption instance for this taxi, or null if not a taxi
         */
        public NetworkBasedEnergyConsumption getTaxiInstance(Id<org.matsim.vehicles.Vehicle> vehicleId) {
            return taxiInstances.get(vehicleId);
        }

        @Override
        public DriveEnergyConsumption create(ElectricVehicle electricVehicle) {
            Id<org.matsim.vehicles.Vehicle> vehicleId = electricVehicle.getId();
            
            // Look up the vehicle type via the scenario Vehicles registry to access
            // the "energyConsumptionType" attribute from engineInformation.
            Vehicle vehicle = vehicles.getVehicles().get(vehicleId);
            if (vehicle != null) {
                VehicleType vehicleType = vehicle.getType();
                Object consumptionTypeAttr = vehicleType.getEngineInformation()
                        .getAttributes().getAttribute("energyConsumptionType");

                if (consumptionTypeAttr != null) {
                    // Car with fixed load state
                    boolean isLoaded = "loaded".equalsIgnoreCase(consumptionTypeAttr.toString());
                    return new NetworkBasedEnergyConsumption(network, defaultLoadedConsumption,
                            defaultUnloadedConsumption, loadedConsumptions, unloadedConsumptions, isLoaded);
                }
            }

            // No attribute (or vehicle not found) → this is a taxi
            // Create a per-vehicle instance with dynamic load state
            NetworkBasedEnergyConsumption taxiInstance = new NetworkBasedEnergyConsumption(
                    network, defaultLoadedConsumption, defaultUnloadedConsumption, loadedConsumptions,
                    unloadedConsumptions);
            taxiInstances.put(vehicleId, taxiInstance);
            return taxiInstance;
        }
        
        private void logEnergyConsumptionStatistics() {
            if (!STATS_LOGGED.compareAndSet(false, true)) {
                return;
            }
            int linksWithLoadedConsumption = 0;
            int linksWithUnloadedConsumption = 0;
            int totalLinks = network.getLinks().size();
            
            for (Link link : network.getLinks().values()) {
                if (link.getAttributes().getAttribute(LOADED_CONSUMPTION_ATTRIBUTE) != null) {
                    linksWithLoadedConsumption++;
                }
                if (link.getAttributes().getAttribute(UNLOADED_CONSUMPTION_ATTRIBUTE) != null) {
                    linksWithUnloadedConsumption++;
                }
            }
            
            System.out.println("Network-based energy consumption statistics:");
            System.out.println("  Total links: " + totalLinks);
            System.out.println("  Links with loaded consumption: " + linksWithLoadedConsumption);
            System.out.println("  Links with unloaded consumption: " + linksWithUnloadedConsumption);
            System.out.println("  Default loaded consumption: " + defaultLoadedConsumption + " J");
            System.out.println("  Default unloaded consumption: " + defaultUnloadedConsumption + " J");
        }
    }
    
    private static final String LOADED_CONSUMPTION_ATTRIBUTE = "energy_consumption_loaded";
    private static final String UNLOADED_CONSUMPTION_ATTRIBUTE = "energy_consumption_unloaded";
    
    private final Network network;
    private final Map<Id<Link>, Double> loadedConsumptions;
    private final Map<Id<Link>, Double> unloadedConsumptions;

    // Configurable default consumption values (J per link)
    private final double defaultLoadedConsumption;
    private final double defaultUnloadedConsumption;

    /**
     * Fixed load state for car vehicles (null = dynamic / taxi behaviour).
     * When non-null, calcEnergyConsumption always uses this value.
     */
    private final Boolean staticLoadedState;
    
    /**
     * Dynamic load state for taxi vehicles.
     * Used only when staticLoadedState is null.
     */
    private volatile boolean dynamicLoadedState = false;
    
    /**
     * Constructor for car instances with a fixed load state.
     */
    private NetworkBasedEnergyConsumption(Network network, double defaultLoadedConsumption,
                                           double defaultUnloadedConsumption,
                                           Map<Id<Link>, Double> loadedConsumptions,
                                           Map<Id<Link>, Double> unloadedConsumptions,
                                           boolean fixedIsLoaded) {
        this.network = network;
        this.defaultLoadedConsumption = defaultLoadedConsumption;
        this.defaultUnloadedConsumption = defaultUnloadedConsumption;
        this.loadedConsumptions = loadedConsumptions;
        this.unloadedConsumptions = unloadedConsumptions;
        this.staticLoadedState = fixedIsLoaded;
    }

    /**
     * Constructor for taxi instances with dynamic load state.
     */
    private NetworkBasedEnergyConsumption(Network network, double defaultLoadedConsumption,
                                           double defaultUnloadedConsumption,
                                           Map<Id<Link>, Double> loadedConsumptions,
                                           Map<Id<Link>, Double> unloadedConsumptions) {
        this.network = network;
        this.defaultLoadedConsumption = defaultLoadedConsumption;
        this.defaultUnloadedConsumption = defaultUnloadedConsumption;
        this.loadedConsumptions = loadedConsumptions;
        this.unloadedConsumptions = unloadedConsumptions;
        this.staticLoadedState = null;
    }
    
    @Override
    public double calcEnergyConsumption(Link link, double travelTime, double linkLength) {
        // For car vehicles: use the fixed load state specified in the vehicle type attribute.
        // For taxi vehicles: staticLoadedState is null → use dynamicLoadedState
        boolean isLoaded = (staticLoadedState != null) ? staticLoadedState : dynamicLoadedState;
        return getConsumptionForLink(link, isLoaded);
    }
    
    /**
     * Set the dynamic load state for this taxi vehicle.
     * Called from NetworkBasedTaxiLoadStateTracker.
     * 
     * @param isLoaded true if the vehicle is carrying passengers, false otherwise
     */
    public void setLoaded(boolean isLoaded) {
        this.dynamicLoadedState = isLoaded;
    }

    /**
     * Get energy consumption for a specific link and load state
     */
    public double getConsumptionForLink(Link link, boolean isLoaded) {
        Double consumption = (isLoaded ? loadedConsumptions : unloadedConsumptions).get(link.getId());
        if (consumption != null) {
            return consumption;
        }

        // Fallback to default values
        return isLoaded ? defaultLoadedConsumption : defaultUnloadedConsumption;
    }

    private static Map<Id<Link>, Double> buildConsumptionMap(Network network, String attributeName) {
        Map<Id<Link>, Double> consumptions = new ConcurrentHashMap<>();
        for (Link link : network.getLinks().values()) {
            Object consumptionObj = link.getAttributes().getAttribute(attributeName);
            if (consumptionObj == null) {
                continue;
            }

            try {
                consumptions.put(link.getId(), parseConsumptionValue(consumptionObj));
            } catch (NumberFormatException e) {
                System.err.println("Warning: Could not parse energy consumption attribute '" + attributeName
                        + "' for link " + link.getId() + ": " + consumptionObj);
            }
        }
        return consumptions;
    }

    private static double parseConsumptionValue(Object consumptionObj) {
        if (consumptionObj instanceof Double d) {
            return d;
        }
        if (consumptionObj instanceof String s) {
            return Double.parseDouble(s);
        }
        return Double.parseDouble(consumptionObj.toString());
    }
}


