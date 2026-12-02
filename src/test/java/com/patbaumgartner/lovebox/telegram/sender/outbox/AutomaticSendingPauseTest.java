package com.patbaumgartner.lovebox.telegram.sender.outbox;

import com.patbaumgartner.lovebox.telegram.sender.scheduler.MessageProperties;
import com.patbaumgartner.lovebox.telegram.sender.services.LoveboxService;
import com.patbaumgartner.lovebox.telegram.sender.services.LoveboxSendResult;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.*;
import java.util.List;
import java.util.concurrent.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

class AutomaticSendingPauseTest {

	@TempDir
	Path directory;

	private LoveboxOutboxRepository repository() {
		var properties = new MessageProperties();
		properties.setOutboxPath(directory.resolve("outbox.db").toString());
		var repository = new LoveboxOutboxRepository(properties);
		repository.initialize();
		return repository;
	}

	@Test
	void pauseRestoresQueuedPictureAndAllowsManualSendsAcrossRestart() throws Exception {
		var repository = repository();
		var remote = mock(LoveboxService.class);
		when(remote.isEnabled()).thenReturn(true);
		repository.enqueue(List.of("active"));
		repository.markSubmitted(repository.findPending().orElseThrow().id(), "remote-active");
		var service = new LoveboxOutboxService(repository, remote);
		Path original = directory.resolve("photo.png");
		Files.createDirectories(directory.resolve("sent"));
		Files.writeString(directory.resolve("sent/photo.png"), "original photo");
		assertThat(service.enqueueAutomatic(List.of("picture"), original.toString())).isTrue();
		service.enqueue(List.of("manual"));
		service.pause();
		assertThat(Files.readString(original)).isEqualTo("original photo");
		assertThat(Files.exists(directory.resolve("sent/photo.png"))).isFalse();
		assertThat(service.enqueueAutomatic(List.of("skipped"), null)).isFalse();
		var reopened = repository();
		var restarted = new LoveboxOutboxService(reopened, remote);
		assertThat(restarted.isPaused()).isTrue();
		reopened.delete(reopened.findActive().orElseThrow().id());
		when(remote.sendImageMessage("manual")).thenReturn(new LoveboxSendResult("manual-id"));
		restarted.poll();
		verify(remote).sendImageMessage("manual");
		restarted.resume();
		restarted.resume();
		assertThat(reopened.findPending()).isEmpty();
		assertThat(restarted.enqueueAutomatic(List.of("future"), null)).isTrue();
	}

	@Test
	void pauseWaitsForInFlightAutomaticWorkAndRejectsLaterWork() throws Exception {
		var repository = repository();
		var remote = mock(LoveboxService.class);
		var service = new LoveboxOutboxService(repository, remote);
		var entered = new CountDownLatch(1);
		var release = new CountDownLatch(1);
		try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
			var sending = executor.submit(() -> service.withAutomaticSending(() -> {
				entered.countDown();
				try {
					if (!release.await(5, TimeUnit.SECONDS)) {
						throw new IllegalStateException("timeout");
					}
				}
				catch (InterruptedException e) {
					throw new IllegalStateException(e);
				}
				return true;
			}));
			assertThat(entered.await(5, TimeUnit.SECONDS)).isTrue();
			var paused = executor.submit(service::pause);
			release.countDown();
			assertThat(sending.get(5, TimeUnit.SECONDS)).isTrue();
			paused.get(5, TimeUnit.SECONDS);
			assertThat(service.withAutomaticSending(() -> {
				throw new AssertionError("must not run");
			})).isFalse();
			assertThat(service.enqueueAutomatic(List.of("skipped"), null)).isFalse();
			verifyNoInteractions(remote);
		}
	}

}
