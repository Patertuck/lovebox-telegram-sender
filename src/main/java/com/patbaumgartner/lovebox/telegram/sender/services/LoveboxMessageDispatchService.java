package com.patbaumgartner.lovebox.telegram.sender.services;

import com.patbaumgartner.lovebox.telegram.sender.outbox.LoveboxOutboxService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;

@Slf4j
@Service
@Profile("!import")
@RequiredArgsConstructor
public class LoveboxMessageDispatchService {

	private final ImageService imageService;

	private final LoveboxOutboxService outboxService;

	private final TelegramMessageService telegramMessageService;

	public void dispatchText(Long sourceChatId, String text) {
		try {
			outboxService.enqueue(imageService.prepareTextMessages(text));
		}
		catch (RuntimeException e) {
			log.error("Failed to submit message to Lovebox.", e);
			telegramMessageService.sendFailureMessage(sourceChatId, "Failed to submit message to Lovebox.");
			throw e;
		}
	}

	public void dispatchTextForScheduler(String text) {
		if (isAutomaticSendingPaused()) {
			return;
		}
		outboxService.enqueueAutomatic(imageService.prepareTextMessages(text), null);
	}

	public boolean isAutomaticSendingPaused() {
		return outboxService.isPaused();
	}

	public boolean withAutomaticSending(java.util.function.Supplier<Boolean> action) {
		return outboxService.withAutomaticSending(action);
	}

	public boolean dispatchAutomaticImage(String image, java.nio.file.Path source) {
		return outboxService.enqueueAutomatic(java.util.List.of(image), source.toAbsolutePath().normalize().toString());
	}

	public boolean nextPage(int updateId) {
		return outboxService.nextPage(updateId);
	}

	public void pauseAutomaticSending() {
		outboxService.pause();
	}

	public void resumeAutomaticSending() {
		outboxService.resume();
	}

	public void dispatchImage(String imageAsBase64) {
		outboxService.enqueue(java.util.List.of(imageAsBase64));
	}

}
