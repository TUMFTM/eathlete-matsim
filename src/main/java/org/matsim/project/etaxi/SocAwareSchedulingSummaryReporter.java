package org.matsim.project.etaxi;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.matsim.core.mobsim.framework.events.MobsimBeforeCleanupEvent;
import org.matsim.core.mobsim.framework.listeners.MobsimBeforeCleanupListener;

public class SocAwareSchedulingSummaryReporter implements MobsimBeforeCleanupListener {
	private static final Logger log = LogManager.getLogger(SocAwareSchedulingSummaryReporter.class);

	private final SocAwareETaxiScheduler scheduler;

	public SocAwareSchedulingSummaryReporter(SocAwareETaxiScheduler scheduler) {
		this.scheduler = scheduler;
	}

	@Override
	public void notifyMobsimBeforeCleanup(MobsimBeforeCleanupEvent e) {
		var unresolvedRequests = scheduler.getUnresolvedSocBlockedRequests();
		String insertionSummary = "SOC-aware charging insertions completed: "
				+ scheduler.getSuccessfulChargingInsertionCount();
		log.info(insertionSummary);
		printToTerminal(insertionSummary);
		if (unresolvedRequests.isEmpty()) {
			String noBlockedRequestsMessage = "SOC-blocked unresolved requests at simulation end: none";
			log.info(noBlockedRequestsMessage);
			printToTerminal(noBlockedRequestsMessage);
			return;
		}

		String blockedRequestSummary = "SOC-blocked unresolved requests at simulation end: "
				+ unresolvedRequests.size();
		log.info(blockedRequestSummary);
		printToTerminal(blockedRequestSummary);
		for (var info : unresolvedRequests) {
			String requestLine = "SOC-blocked unresolved request: " + info.requestId() + "[origin=" + info.fromLinkId()
					+ ", destination=" + info.toLinkId() + ", passengerIds=" + info.passengerIds()
					+ ", pickupEnergy=" + info.pickupDriveEnergy() + ", occupiedEnergy="
					+ info.occupiedDriveEnergy() + ", requiredEnergy=" + info.totalRequiredEnergy()
					+ ", availableCharge=" + info.availableCharge() + "]";
			log.info(requestLine);
			//printToTerminal(requestLine);
		}
	}

	private static void printToTerminal(String message) {
		System.out.println("[SocAwareSchedulingSummaryReporter] " + message);
	}
}
