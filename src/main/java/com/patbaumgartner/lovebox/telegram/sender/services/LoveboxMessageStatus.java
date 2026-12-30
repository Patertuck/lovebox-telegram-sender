package com.patbaumgartner.lovebox.telegram.sender.services;

public record LoveboxMessageStatus(String messageId, String status, boolean heartsSent) {
	public LoveboxMessageStatus(String messageId, String status) {
		this(messageId, status, false);
	}
}
