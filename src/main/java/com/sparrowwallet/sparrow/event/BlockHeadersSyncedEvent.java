package com.sparrowwallet.sparrow.event;

/**
 * Posted each time a run of the block headers sync succeeds. Any wallet whose stored block height was held back to the verified headers can then
 * store the height it has scanned to.
 */
public class BlockHeadersSyncedEvent {
}
