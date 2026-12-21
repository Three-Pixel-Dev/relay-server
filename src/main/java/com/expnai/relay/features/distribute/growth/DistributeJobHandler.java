package com.expnai.relay.features.distribute.growth;

import com.expnai.relay.domain.entity.RelayDistributeJob;

/** Does one kind of timed Distribute job. */
public interface DistributeJobHandler {

	String jobType();

	/** Returns what happened. Throwing retries the job later. */
	String run(RelayDistributeJob job);
}
