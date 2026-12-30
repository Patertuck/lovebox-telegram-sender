package com.patbaumgartner.lovebox.telegram.sender.outbox;

import com.patbaumgartner.lovebox.telegram.sender.services.LoveboxMessageStatus;
import com.patbaumgartner.lovebox.telegram.sender.services.LoveboxSendResult;
import com.patbaumgartner.lovebox.telegram.sender.services.LoveboxService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.annotation.Profile;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.util.List;

@Slf4j
@Service
@Profile("!import")
@RequiredArgsConstructor
public class LoveboxOutboxService {

	private final LoveboxOutboxRepository repository;

	private final LoveboxService loveboxService;

	private final Object processingLock = new Object();

	public void enqueue(List<String> imagesAsBase64) {
		synchronized (processingLock) {
			enqueueInternal(imagesAsBase64, false, null);
		}
	}

	public boolean enqueueAutomatic(List<String> imagesAsBase64, String picturePath) {
		synchronized (processingLock) {
			if (repository.isPaused()) {
				return false;
			}
			enqueueInternal(imagesAsBase64, true, picturePath);
			return true;
		}
	}

	private void enqueueInternal(List<String> images, boolean automatic, String picturePath) {
		if (!loveboxService.isEnabled()) {
			images.forEach(loveboxService::sendImageMessage);
			return;
		}
		if (automatic) {
			repository.enqueue(images, true, picturePath);
		}
		else {
			repository.enqueue(images);
		}
		trySendIfIdle();
	}

	public boolean isPaused() {
		return repository.isPaused();
	}

	// Keep picture reservation/archival within the same boundary as pause and delivery.
	public boolean withAutomaticSending(java.util.function.Supplier<Boolean> action) {
		synchronized (processingLock) {
			return !repository.isPaused() && action.get();
		}
	}

	public void pause() {
		synchronized (processingLock) {
			repository.setPaused(true);
			for (String picture : repository.pendingPicturePaths()) {
				java.nio.file.Path original = java.nio.file.Path.of(picture);
				for (String folder : List.of("sent", ".sending")) {
					java.nio.file.Path saved = original.getParent().resolve(folder).resolve(original.getFileName());
					try {
						if (java.nio.file.Files.exists(saved)) {
							if (!java.nio.file.Files.exists(original)) {
								java.nio.file.Files.copy(saved, original);
							}
							java.nio.file.Files.delete(saved);
						}
					}
					catch (java.io.IOException e) {
						throw new IllegalStateException("Could not restore unused picture " + original, e);
					}
				}
			}
			repository.discardAutomaticPending();
		}
	}

	public void resume() {
		synchronized (processingLock) {
			// Finish any interrupted pause cleanup before enabling future sends.
			if (repository.isPaused()) {
				pause();
			}
			repository.setPaused(false);
		}
	}

	@Scheduled(fixedDelayString = "${lovebox.poll-interval:10s}", initialDelayString = "1s")
	public void poll() {
		if (!loveboxService.isEnabled()) {
			return;
		}
		synchronized (processingLock) {
			try {
				var active = repository.findActive();
				if (active.isPresent()) {
					if (!canAdvance(active.get())) {
						return;
					}
					repository.delete(active.get().id());
					log.info("Lovebox message {} was read; advancing the outbox.", active.get().remoteMessageId());
				}
				sendNextPending();
			}
			catch (RuntimeException e) {
				log.warn("Could not advance the Lovebox outbox; it will be retried.", e);
			}
		}
	}

	public boolean nextPage(int updateId) {
		synchronized (processingLock) {
			var active = repository.findActive();
			if (active.isEmpty() || !repository.hasContinuation(active.get()))
				return false;
			if (!repository.grantManualAdvance(active.get().id(), updateId))
				return false;
			// The durable grant lets polling retry submission after a transient failure.
			repository.delete(active.get().id());
			sendNextPending();
			return true;
		}
	}

	private boolean canAdvance(OutboxMessage active) {
		if (active.advanceGranted())
			return true;
		boolean continuation = repository.hasContinuation(active);
		boolean ready = isRead(active, continuation);
		if (ready && continuation)
			repository.grantAdvance(active.id());
		return ready;
	}

	private boolean isRead(OutboxMessage active, boolean requireHeart) {
		List<LoveboxMessageStatus> statuses = loveboxService.getMessages();
		return statuses.stream()
			.filter(status -> active.remoteMessageId().equals(status.messageId()))
			.anyMatch(status -> "read".equalsIgnoreCase(status.status()) && (!requireHeart || status.heartsSent()));
	}

	private void trySendIfIdle() {
		synchronized (processingLock) {
			try {
				if (repository.findActive().isEmpty()) {
					sendNextPending();
				}
			}
			catch (RuntimeException e) {
				log.warn("Lovebox message is safely queued but could not be submitted yet; it will be retried.", e);
			}
		}
	}

	private void sendNextPending() {
		repository.findPending().ifPresent(message -> {
			LoveboxSendResult result = loveboxService.sendImageMessage(message.imageAsBase64());
			repository.markSubmitted(message.id(), result.messageId());
			log.info("Submitted Lovebox outbox item {} as message {}.", message.id(), result.messageId());
		});
	}

}
