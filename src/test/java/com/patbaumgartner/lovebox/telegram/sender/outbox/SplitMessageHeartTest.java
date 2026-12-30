package com.patbaumgartner.lovebox.telegram.sender.outbox;

import com.patbaumgartner.lovebox.telegram.sender.scheduler.MessageProperties;
import com.patbaumgartner.lovebox.telegram.sender.services.LoveboxMessageStatus;
import com.patbaumgartner.lovebox.telegram.sender.services.LoveboxSendResult;
import com.patbaumgartner.lovebox.telegram.sender.services.LoveboxService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Path;
import java.util.List;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

class SplitMessageHeartTest {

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
	void openingHoldsPageAndEachHeartReleasesOnlyItsOwnContinuation() {
		var repository = repository();
		var remote = mock(LoveboxService.class);
		when(remote.isEnabled()).thenReturn(true);
		when(remote.sendImageMessage(anyString())).thenAnswer(i -> new LoveboxSendResult("remote-" + i.getArgument(0)));
		var service = new LoveboxOutboxService(repository, remote);
		service.enqueue(List.of("one", "two", "three"));
		service.enqueue(List.of("tomorrow"));
		when(remote.getMessages()).thenReturn(List.of(new LoveboxMessageStatus("remote-one", "read", false)));
		service.poll();
		verify(remote, never()).sendImageMessage("two");
		when(remote.getMessages()).thenReturn(List.of(new LoveboxMessageStatus("remote-one", "read", true)));
		service.poll();
		service.poll();
		verify(remote, times(1)).sendImageMessage("two");
		verify(remote, never()).sendImageMessage("three");
		// Group boundaries survive a restart. A duplicated Telegram update cannot skip
		// another page.
		service = new LoveboxOutboxService(repository(), remote);
		assertThat(service.nextPage(42)).isTrue();
		assertThat(service.nextPage(42)).isFalse();
		when(remote.getMessages()).thenReturn(List.of(new LoveboxMessageStatus("remote-three", "read", false)));
		service.poll();
		verify(remote).sendImageMessage("tomorrow");
		assertThat(service.nextPage(43)).isFalse();
	}

	@Test
	void failedSubmissionIsRetriedWithoutAnotherHeartAfterRestart() {
		var repository = repository();
		var remote = mock(LoveboxService.class);
		when(remote.isEnabled()).thenReturn(true);
		when(remote.sendImageMessage("one")).thenReturn(new LoveboxSendResult("remote-one"));
		when(remote.sendImageMessage("two")).thenThrow(new IllegalStateException("offline"))
			.thenReturn(new LoveboxSendResult("remote-two"));
		var service = new LoveboxOutboxService(repository, remote);
		service.enqueue(List.of("one", "two"));
		when(remote.getMessages()).thenReturn(List.of(new LoveboxMessageStatus("remote-one", "read", true)));
		service.poll();
		new LoveboxOutboxService(repository(), remote).poll();
		assertThat(repository.findActive().orElseThrow().remoteMessageId()).isEqualTo("remote-two");
		verify(remote, times(2)).sendImageMessage("two");
	}

	@Test
	void migratesLegacyRowsWithoutGuessingSplitBoundaries() throws Exception {
		try (var connection = java.sql.DriverManager.getConnection("jdbc:sqlite:" + directory.resolve("outbox.db"));
				var statement = connection.createStatement()) {
			statement.execute(
					"CREATE TABLE lovebox_outbox (id INTEGER PRIMARY KEY AUTOINCREMENT, image_base64 TEXT NOT NULL, remote_message_id TEXT)");
			statement.execute(
					"INSERT INTO lovebox_outbox (image_base64, remote_message_id) VALUES ('old-page', 'old-remote')");
		}
		var repository = repository();
		var active = repository.findActive().orElseThrow();
		assertThat(active.remoteMessageId()).isEqualTo("old-remote");
		assertThat(active.groupId()).isNull();
		assertThat(repository.hasContinuation(active)).isFalse();
	}

	@Test
	void discardingAutomaticContinuationRemovesHeartRequirement() {
		var repository = repository();
		repository.enqueue(List.of("one", "two"), true, null);
		var active = repository.findPending().orElseThrow();
		repository.markSubmitted(active.id(), "remote-one");
		assertThat(repository.hasContinuation(active)).isTrue();
		repository.discardAutomaticPending();
		assertThat(repository.hasContinuation(active)).isFalse();
	}

}
