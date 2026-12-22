# eATHLETE MATSim

This repository enables electrified road freight simulation with MATSim 2025.0.
With the prerequisite of suitable MATSim input files, electric trucks can be simulated under different automation
scenarios. The provided example runs with Java 21 and the files in this repository.

![Automation configurations for electrified road freight](docs/images/260610_Automation_Configs.svg)

The figure shows two operating models. **Hub-based operation (SAE Level 4)** combines manual regional legs with autonomous highway transport and tractor swaps. **Origin-to-destination (O?D) operation** follows a prepared trip plan for either manual driving (SAE Level 0) or full automation (SAE Level 5). The bundled example includes both hub-based and O?D orders.

## Quick start

### 1. Clone the repository

Install Git and make sure you have access to the GitLab repository. The first build needs internet access to download dependencies and, if you use Docker, the build image.

```sh
git clone https://gitlab.lrz.de/ftm-electric-powertrain/ev-operations/eathlete-matsim.git
cd eathlete-matsim
```

The checkout includes the Maven wrapper and the complete example scenario. Run the remaining commands from the repository root.

### 2. Build and run the example

#### Docker

Install and start Docker with Linux containers enabled. Run `docker version` and check that it shows a **Server** section. The image provides Maven and Java 21, so Docker users can skip the local Java setup.

**Windows PowerShell**

```powershell
docker run --rm --mount "type=bind,source=$($PWD.Path),target=/app" -w /app maven:3.9.9-eclipse-temurin-21 mvn clean package -DskipTests
docker run --rm --mount "type=bind,source=$($PWD.Path),target=/app" -w /app maven:3.9.9-eclipse-temurin-21 java -Xmx1g -jar target/eathlete-matsim.jar examples/s-example/config.xml
```

**Linux or macOS**

```sh
docker run --rm --mount "type=bind,source=$(pwd),target=/app" -w /app maven:3.9.9-eclipse-temurin-21 mvn clean package -DskipTests
docker run --rm --mount "type=bind,source=$(pwd),target=/app" -w /app maven:3.9.9-eclipse-temurin-21 java -Xmx1g -jar target/eathlete-matsim.jar examples/s-example/config.xml
```

#### Local Java

Install a Java 21 JDK. Replace the sample `JAVA_HOME` path below with your JDK installation directory, and confirm `java -version` reports Java 21 before building.

**Windows PowerShell**

```powershell
$env:JAVA_HOME = 'C:\path\to\jdk-21'
$env:Path = "$env:JAVA_HOME\bin;$env:Path"
java -version
.\mvnw.cmd clean package -DskipTests
```

**Linux or macOS**

```sh
export JAVA_HOME="/path/to/jdk-21"
export PATH="$JAVA_HOME/bin:$PATH"
java -version
./mvnw clean package -DskipTests
```

Run the bundled example from the repository root.

```sh
java -Xmx1g -jar target/eathlete-matsim.jar examples/s-example/config.xml
```

### 3. Check the results

Both workflows write the JAR to `target/eathlete-matsim.jar` and the simulation results to `output/s-example/` on
your machine. The example simulates three days of mixed-automation freight with 25 autonomous trucks and manually
driven trucks, using 60-second timesteps. After the run completes, check for `output/s-example/ITERS/it.0/0.events.xml.gz`.
Rerunning can overwrite outputs. To keep earlier results, change `controller.outputDirectory` before rerunning.

You can also download `target/eathlete-matsim.jar` from the GitLab CI build artifacts and use the run command for your chosen workflow.

For modifications, the entry point file is `org.matsim.project.RunEAthlete`.

## Run a custom scenario

Use the [bundled config](examples/s-example/config.xml) as a template. Its six input paths are relative to the config file.

| Input | Purpose |
| --- | --- |
| `hub_graph.xml` | Network, including hub connectors and link energy attributes |
| `input_plan.xml` | Freight orders and manually driven vehicle plans |
| `link_travel_times.csv.gz` | Initial link travel times for autonomous dispatch |
| `evehicles.xml` | Vehicle types and electric vehicle definitions |
| `dvrp_vehicles.xml` | Autonomous fleet, start links, and service times |
| `charger_network.xml` | Charger locations, power, and plug counts |

For custom scenarios, replace `examples/s-example/config.xml` in the run command with your config path. When using Docker, keep the scenario and its input files inside the mounted checkout. For example, with a config at `scenarios/my-scenario/config.xml`:

```sh
java -Xmx1g -jar target/eathlete-matsim.jar "scenarios/my-scenario/config.xml"
```

The Docker run command takes the same relative config path after `target/eathlete-matsim.jar`.


## MATSim adaptions and assumptions

### Shared simulation settings and outputs
- **Driving energy.** The energy model reads `energy_consumption_loaded` and `energy_consumption_unloaded` in joules per link. Missing values default to zero. Auxiliary energy use is disabled.
- **Charging infrastructure.** Battery charging uses the configured `plug_power` in kW directly and limits delivered energy to the battery's remaining capacity. Chargers support queueing and advance assignment. The runner aligns charging updates and rule-based and assignment-based e-taxi state-of-charge checks with the QSim timestep.
- **Bundled scenario.** The `RunEAthlete` runner combines MATSim's EV and DVRP modules. The default simulation uses 60-second timesteps, and runs a single iteration with the selected plans.
- **Outputs and diagnostics.** Event and plan files follow the controller's write intervals. The runner logs missing-energy events. For hub dispatch it also collects taxi event sequences and executed schedules and reports charging insertions at simulation end. 


### Hub-based operation (SAE Level 4)

![MATSim hub diagram showing highway connections, tractor operations, and auxiliary links for regional trips and order completion](docs/images/260313_matsim_hub_simulation_approach.png)

A manual tractor brings the trailer from its origin region to the first hub. The trailer is transferred to an autonomous tractor for the highway leg and back to a manual tractor for delivery from the destination hub. In the bundled network, the inbound hub connector is used for decoupling and charging, and the outbound connector is used for coupling.

- **Regional legs.** MATSim represents the manual regional legs as teleported `walk` trips. The custom router sums the length and travel time of each endpoint link that allows `walk`, counting a shared link once. Each link's travel time is its length divided by its free speed at departure. 
- **Dispatch.** MATSim represents orders as passengers and autonomous tractors as vehicles in one e-taxi mode. The `maxWaitTime` route-planning setting is set to the full three days. Requests can still be served after that time. 
- **Energy on the highway leg.** Autonomous tractors have no fixed `energyConsumptionType` switch between loaded and unloaded consumption as orders board and leave. Before assigning a request, the custom rule-based optimizer checks the energy for the unloaded drive to pickup and the loaded drive to drop-off. It can insert a pre-pickup stop at a reachable, compatible charger if a full battery covers the remaining trip. It selects the feasible option with the shortest estimated driving time and accounts for estimated queueing in the schedule. The charging strategy targets 100% state of charge. If the assignment is infeasible, the request stays pending.

### Origin-to-destination operation (SAE Levels 0 and 5)

For both automation levels, the prepared input plan defines the trip and its charging stops. The non-hub plan generator represents both levels with MATSim `car` legs. It accounts for travel time after the last charging stop through a timed `order_completion` activity on an auxiliary link.

- **Fixed load state.** Set `energyConsumptionType` in the vehicle type's engine information to `loaded` or `unloaded` to fix which energy value the vehicle uses.
- **Preassigned charging breaks.** Put a `wait_for_charge` activity on the charger link, use the same ID for the person and EV, and set the activity's maximum duration to the planned break length. The runner disables MATSim's standard charging interaction duration enforcement and uses this activity to enforce the break. A truck that already meets its departure energy target parks without joining the queue or occupying a plug. Otherwise, it requests a plug, charges to the target, and stays plugged in until departure. The planned stop duration starts at plug-in for trucks that need charging and at the start of the activity for trucks that park. Queue time is additional. The truck departs once the planned duration has elapsed and the battery meets the target.
- **Arrival reserve (L0/L5 only).** In `config.xml`, the example sets `minArivalSoc` in the `ev` module to `0.2`. This adds 20% of battery capacity to the next leg's estimated energy demand, capped at a full battery. For a 400 kWh truck, a 180 kWh leg requires 260 kWh at departure. A 396 kWh leg requires 400 kWh, leaving only 4 kWh on arrival. The reserve accepts values from 0 to 1 and defaults to 0 when omitted. L4 uses its own optimizer settings.

Simultaneous simulation of orders from multiple automation levels is possible.

## Relationship to the eATHLETE main repository

The preprocessing that is required to obtain the MATSim input files is provided in an additional repository accessible [here](https://github.com/TUMFTM/eathlete).
The resulting inputs are already prepared for use here.
The broader project generates different scenarios, sizes fleets and chargers, runs an optimized variant, and postprocesses a set of simulation results.
