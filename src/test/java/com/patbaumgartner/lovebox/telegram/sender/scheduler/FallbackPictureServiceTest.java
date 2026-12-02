package com.patbaumgartner.lovebox.telegram.sender.scheduler;

import com.patbaumgartner.lovebox.telegram.sender.rest.clients.LoveboxRestClientProperties;
import com.patbaumgartner.lovebox.telegram.sender.services.ImageService;
import com.patbaumgartner.lovebox.telegram.sender.services.LoveboxMessageDispatchService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.*;

class FallbackPictureServiceTest {

	@TempDir
	Path temporaryDirectory;

	@Test
	void sendsAndArchivesAnUnusedPicture() throws Exception {
		Path picturesDirectory = temporaryDirectory.resolve("pictures");
		Files.createDirectories(picturesDirectory);
		Path picture = Files.writeString(picturesDirectory.resolve("photo.png"), "picture");
		FallbackPictureService service = serviceFor(picturesDirectory);

		assertTrue(service.sendRandomPicture());
		assertFalse(service.sendRandomPicture());

		verify(dispatchService, times(1)).dispatchAutomaticImage(eq("base64"), any());
		assertFalse(Files.exists(picture));
		assertTrue(Files.exists(picturesDirectory.resolve("sent/photo.png")));
	}

	@Test
	void skipsUnsupportedFilesWhenNoPictureIsAvailable() throws Exception {
		Path picturesDirectory = temporaryDirectory.resolve("pictures");
		Files.createDirectories(picturesDirectory);
		Files.writeString(picturesDirectory.resolve("notes.txt"), "not a picture");

		assertFalse(serviceFor(picturesDirectory).sendRandomPicture());

		verifyNoInteractions(imageService);
	}

	@Test
	void skipsUnreadablePictureAndSendsAnotherCandidate() throws Exception {
		Path picturesDirectory = temporaryDirectory.resolve("pictures");
		Files.createDirectories(picturesDirectory);
		Files.writeString(picturesDirectory.resolve("broken.png"), "broken");
		Files.writeString(picturesDirectory.resolve("valid.jpg"), "valid");
		FallbackPictureService service = serviceFor(picturesDirectory);
		when(imageService.resizeImageToBase64(argThat(file -> file != null && file.getName().equals("broken.png")),
				isNull()))
			.thenThrow(new IllegalStateException("Unreadable image"));

		assertTrue(service.sendRandomPicture());

		assertTrue(Files.exists(picturesDirectory.resolve("broken.png")));
		assertTrue(Files.exists(picturesDirectory.resolve("sent/valid.jpg")));
	}

	@Test
	void returnsPictureToSourceDirectoryWhenSubmissionFails() throws Exception {
		Path picturesDirectory = temporaryDirectory.resolve("pictures");
		Files.createDirectories(picturesDirectory);
		Path picture = Files.writeString(picturesDirectory.resolve("photo.jpg"), "picture");
		FallbackPictureService service = serviceFor(picturesDirectory);
		when(dispatchService.dispatchAutomaticImage(eq("base64"), any()))
			.thenThrow(new IllegalStateException("Lovebox unavailable"));

		assertFalse(service.sendRandomPicture());

		assertTrue(Files.exists(picture));
		assertFalse(Files.exists(picturesDirectory.resolve("sent/photo.jpg")));
	}

	@Test
	void pausedRunLeavesPictureUntouched() throws Exception {
		Path picturesDirectory = temporaryDirectory.resolve("pictures");
		Files.createDirectories(picturesDirectory);
		Path picture = Files.writeString(picturesDirectory.resolve("photo.png"), "picture");
		var service = serviceFor(picturesDirectory);
		doReturn(false).when(dispatchService).withAutomaticSending(any());
		assertFalse(service.sendRandomPicture());
		assertTrue(Files.exists(picture));
		assertFalse(Files.exists(picturesDirectory.resolve(".sending")));
		verifyNoInteractions(imageService);
	}

	private final ImageService imageService = mock(ImageService.class);

	private final LoveboxMessageDispatchService dispatchService = mock(LoveboxMessageDispatchService.class);

	private FallbackPictureService serviceFor(Path picturesDirectory) {
		MessageProperties messageProperties = new MessageProperties();
		messageProperties.setPicturesPath(picturesDirectory.toString());
		LoveboxRestClientProperties loveboxProperties = new LoveboxRestClientProperties();
		loveboxProperties.setEnabled(true);
		when(imageService.resizeImageToBase64(any(), isNull())).thenReturn("base64");
		when(dispatchService.withAutomaticSending(any())).thenAnswer(call -> {
			java.util.function.Supplier<Boolean> action = call.getArgument(0);
			return action.get();
		});
		org.mockito.Mockito.lenient().when(dispatchService.dispatchAutomaticImage(anyString(), any())).thenReturn(true);
		return new FallbackPictureService(messageProperties, loveboxProperties, imageService, dispatchService);
	}

}
