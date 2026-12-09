/*
 * Local override for MATSim's taxi analysis module.
 *
 * The fleet-simulation pipeline only consumes events.xml. MATSim's default taxi
 * module always registers TaxiStatsDumper, which computes daily taxi stats after
 * mobsim and can fail in DurationStats on the current runtime. Keep the event
 * collectors available for compatibility, but do not register the stats writer.
 */
package org.matsim.contrib.taxi.analysis;

import org.matsim.contrib.dvrp.analysis.ExecutedScheduleCollector;
import org.matsim.contrib.dvrp.run.AbstractDvrpModeModule;
import org.matsim.contrib.taxi.run.TaxiConfigGroup;

public class TaxiModeAnalysisModule extends AbstractDvrpModeModule {
	public TaxiModeAnalysisModule(TaxiConfigGroup taxiCfg) {
		super(taxiCfg.getMode());
	}

	@Override
	public void install() {
		bindModal(TaxiEventSequenceCollector.class).toProvider(
				modalProvider(getter -> new TaxiEventSequenceCollector(getMode()))).asEagerSingleton();
		addEventHandlerBinding().to(modalKey(TaxiEventSequenceCollector.class));

		bindModal(ExecutedScheduleCollector.class).toProvider(
				modalProvider(getter -> new ExecutedScheduleCollector(getMode()))).asEagerSingleton();
		addEventHandlerBinding().to(modalKey(ExecutedScheduleCollector.class));
	}
}
