package com.patbaumgartner.lovebox.telegram.sender.telegram;

import com.patbaumgartner.lovebox.telegram.sender.services.*;
import org.junit.jupiter.api.Test;
import org.telegram.telegrambots.meta.api.objects.Update;
import org.telegram.telegrambots.meta.api.objects.message.Message;
import org.telegram.telegrambots.meta.api.objects.chat.Chat;
import static org.mockito.Mockito.*;

class LoveboxBotTest {

	private final TelegramMessageService telegram = mock(TelegramMessageService.class);

	private final LoveboxMessageDispatchService dispatch = mock(LoveboxMessageDispatchService.class);

	private final ImageService images = mock(ImageService.class);

	private final LoveboxBotProperties properties = new LoveboxBotProperties();

	private Update update(String text) {
		Chat chat = Chat.builder().id(42L).type("private").build();
		chat.setId(42L);
		Message message = new Message();
		message.setChat(chat);
		message.setText(text);
		Update update = new Update();
		update.setMessage(message);
		return update;
	}

	@Test
	void handlesCommandsBeforeForwardingAndPreservesManualText() {
		properties.setUsername("testbot");
		when(telegram.isAllowedChat(42L)).thenReturn(true);
		var bot = new LoveboxBot(properties, images, telegram, dispatch);
		bot.consume(update("/pause"));
		bot.consume(update("/pause@testbot"));
		bot.consume(update("/resume"));
		bot.consume(update("hello"));
		verify(dispatch, times(2)).pauseAutomaticSending();
		verify(dispatch).resumeAutomaticSending();
		verify(dispatch).dispatchText(42L, "hello");
		verifyNoMoreInteractions(dispatch);
		verifyNoInteractions(images);
	}

	@Test
	void nextCommandUsesAuthorizationAndNeverBecomesMessageText() {
		properties.setUsername("testbot");
		var bot = new LoveboxBot(properties, images, telegram, dispatch);
		var command = update("/next@testbot");
		command.setUpdateId(123);
		bot.consume(command);
		verifyNoInteractions(dispatch);
		when(telegram.isAllowedChat(42L)).thenReturn(true);
		when(dispatch.nextPage(123)).thenReturn(true);
		bot.consume(command);
		verify(dispatch).nextPage(123);
		verifyNoMoreInteractions(dispatch);
		verify(telegram).sendTextMessage(42L, "Next page submitted to Lovebox.");
	}

	@Test
	void unauthorizedChatCannotChangePauseState() {
		new LoveboxBot(properties, images, telegram, dispatch).consume(update("/pause"));
		verifyNoInteractions(dispatch, images);
	}

	@Test
	void manualPhotoStillUsesManualDispatchAfterPause() {
		when(telegram.isAllowedChat(42L)).thenReturn(true);
		var photo = mock(Message.class);
		Chat chat = Chat.builder().id(42L).type("private").build();
		when(photo.getChat()).thenReturn(chat);
		when(photo.getChatId()).thenReturn(42L);
		when(photo.hasPhoto()).thenReturn(true);
		var file = new java.io.File("photo.png");
		when(telegram.downloadImageFromPhotoMessage(photo)).thenReturn(file);
		when(images.resizeImageToBase64(file, null)).thenReturn("image");
		Update update = new Update();
		update.setMessage(photo);
		var bot = new LoveboxBot(properties, images, telegram, dispatch);
		bot.consume(update("/pause"));
		bot.consume(update);
		verify(dispatch).pauseAutomaticSending();
		verify(dispatch).dispatchImage("image");
	}

}
