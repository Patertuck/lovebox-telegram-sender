package com.patbaumgartner.lovebox.telegram.sender.outbox;

public record OutboxMessage(long id, String imageAsBase64, String remoteMessageId, String groupId,
		boolean advanceGranted) {
	public OutboxMessage(long id, String imageAsBase64, String remoteMessageId) {
		this(id, imageAsBase64, remoteMessageId, null, false);
	}
}
