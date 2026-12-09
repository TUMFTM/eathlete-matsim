package org.matsim.project;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

import org.matsim.api.core.v01.Id;
import org.matsim.api.core.v01.events.PersonEntersVehicleEvent;
import org.matsim.api.core.v01.events.PersonLeavesVehicleEvent;
import org.matsim.api.core.v01.events.handler.PersonEntersVehicleEventHandler;
import org.matsim.api.core.v01.events.handler.PersonLeavesVehicleEventHandler;
import org.matsim.vehicles.Vehicle;
import org.matsim.vehicles.Vehicles;

/**
 * Event handler that tracks the load state of taxi vehicles for network-based energy consumption.
 * This handler monitors when passengers enter and leave vehicles to determine
 * whether a taxi is loaded (carrying passengers) or unloaded (empty).
 */
public class NetworkBasedTaxiLoadStateTracker implements PersonEntersVehicleEventHandler, PersonLeavesVehicleEventHandler {
    
    private final Map<Id<Vehicle>, Set<Id<?>>> vehiclePassengers = new HashMap<>();
    private final NetworkBasedEnergyConsumption.Factory consumptionFactory;
    private final Vehicles vehicles;
    
    public NetworkBasedTaxiLoadStateTracker(NetworkBasedEnergyConsumption.Factory consumptionFactory,
            Vehicles vehicles) {
        this.consumptionFactory = consumptionFactory;
        this.vehicles = vehicles;
    }
    
    @Override
    public void handleEvent(PersonEntersVehicleEvent event) {
        Id<Vehicle> vehicleId = event.getVehicleId();
        
        // Skip driver entries (drivers typically have specific IDs or patterns)
        String personId = event.getPersonId().toString();
        if (isDriver(personId, vehicleId)) {
            return; // Skip driver entries
        }
        
        // Track passengers per vehicle, avoid double-counting.
        Set<Id<?>> passengers = vehiclePassengers.computeIfAbsent(vehicleId, key -> new HashSet<>());
        if (!passengers.add(event.getPersonId())) {
            return;
        }

        int capacity = getVehicleCapacity(vehicleId);
        if (capacity > 0 && passengers.size() > capacity) {
            System.err.println("Warning: Vehicle " + vehicleId + " over capacity ("
                    + passengers.size() + " > " + capacity + "), ignoring passenger " + event.getPersonId());
            passengers.remove(event.getPersonId());
            return;
        }
        
        // Update energy consumption model for this specific taxi
        NetworkBasedEnergyConsumption taxiConsumption = consumptionFactory.getTaxiInstance(vehicleId);
        if (taxiConsumption != null) {
            boolean isLoaded = !passengers.isEmpty();
            taxiConsumption.setLoaded(isLoaded);
            
        }
    }
    
    @Override
    public void handleEvent(PersonLeavesVehicleEvent event) {
        Id<Vehicle> vehicleId = event.getVehicleId();
        
        // Skip driver exits
        String personId = event.getPersonId().toString();
        if (isDriver(personId, vehicleId)) {
            return; // Skip driver exits
        }
        
        // Decrement passenger count
        Set<Id<?>> passengers = vehiclePassengers.get(vehicleId);
        if (passengers != null) {
            passengers.remove(event.getPersonId());
        }
        
        // Update energy consumption model for this specific taxi
        NetworkBasedEnergyConsumption taxiConsumption = consumptionFactory.getTaxiInstance(vehicleId);
        if (taxiConsumption != null) {
            boolean isLoaded = passengers != null && !passengers.isEmpty();
            taxiConsumption.setLoaded(isLoaded);
            
        }
    }

    private boolean isDriver(String personId, Id<Vehicle> vehicleId) {
        return personId.contains("driver")
                || personId.equals(vehicleId.toString())
                || personId.startsWith("taxi_driver")
                || personId.startsWith("driver_");
    }

    private int getVehicleCapacity(Id<Vehicle> vehicleId) {
        Vehicle vehicle = vehicles.getVehicles().get(vehicleId);
        if (vehicle == null || vehicle.getType() == null || vehicle.getType().getCapacity() == null) {
            return 1;
        }
        return (int)Math.round(vehicle.getType().getCapacity().getSeats());
    }
    
}
