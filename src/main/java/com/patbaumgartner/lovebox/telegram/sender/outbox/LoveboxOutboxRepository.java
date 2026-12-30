package com.patbaumgartner.lovebox.telegram.sender.outbox;

import com.patbaumgartner.lovebox.telegram.sender.scheduler.MessageProperties;
import jakarta.annotation.PostConstruct;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Repository;
import org.springframework.context.annotation.Profile;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.List;
import java.util.Optional;

@Repository
@Profile("!import")
@RequiredArgsConstructor
public class LoveboxOutboxRepository {

	private final MessageProperties messageProperties;

	@PostConstruct
	void initialize() {
		Path path = databasePath();
		try {
			Path parent = path.getParent();
			if (parent != null) {
				Files.createDirectories(parent);
			}
		}
		catch (IOException e) {
			throw new IllegalStateException("Failed to create Lovebox outbox directory", e);
		}
		try (Connection connection = openConnection(); Statement statement = connection.createStatement()) {
			statement.execute("""
					CREATE TABLE IF NOT EXISTS lovebox_outbox (
					  id INTEGER PRIMARY KEY AUTOINCREMENT,
					  image_base64 TEXT NOT NULL,
					  automatic INTEGER NOT NULL DEFAULT 0,
					                 picture_path TEXT,
					                 remote_message_id TEXT
					)
					""");
			// Existing installations can have an empty outbox table with the old schema.
			var columns = new java.util.HashSet<String>();
			try (ResultSet rs = statement.executeQuery("PRAGMA table_info(lovebox_outbox)")) {
				while (rs.next()) {
					columns.add(rs.getString("name"));
				}
			}
			if (!columns.contains("automatic")) {
				statement.execute("ALTER TABLE lovebox_outbox ADD COLUMN automatic INTEGER NOT NULL DEFAULT 0");
			}
			if (!columns.contains("picture_path")) {
				statement.execute("ALTER TABLE lovebox_outbox ADD COLUMN picture_path TEXT");
			}
			if (!columns.contains("group_id")) {
				statement.execute("ALTER TABLE lovebox_outbox ADD COLUMN group_id TEXT");
			}
			if (!columns.contains("advance_granted")) {
				statement.execute("ALTER TABLE lovebox_outbox ADD COLUMN advance_granted INTEGER NOT NULL DEFAULT 0");
			}
			statement.execute("CREATE TABLE IF NOT EXISTS next_updates (update_id INTEGER PRIMARY KEY)");
			statement.execute(
					"CREATE TABLE IF NOT EXISTS sending_state (id INTEGER PRIMARY KEY CHECK (id = 1), paused INTEGER NOT NULL)");
			statement.execute("INSERT OR IGNORE INTO sending_state VALUES (1, 0)");
		}
		catch (SQLException e) {
			throw new IllegalStateException("Failed to initialize Lovebox outbox", e);
		}
	}

	public void enqueue(List<String> imagesAsBase64) {
		enqueue(imagesAsBase64, false, null);
	}

	public void enqueue(List<String> imagesAsBase64, boolean automatic, String picturePath) {
		if (imagesAsBase64.isEmpty()) {
			return;
		}
		try (Connection connection = openConnection();
				PreparedStatement statement = connection.prepareStatement(
						"INSERT INTO lovebox_outbox (image_base64, automatic, picture_path, group_id) VALUES (?, ?, ?, ?)")) {
			connection.setAutoCommit(false);
			try {
				String groupId = java.util.UUID.randomUUID().toString();
				for (String image : imagesAsBase64) {
					statement.setString(1, image);
					statement.setBoolean(2, automatic);
					statement.setString(3, picturePath);
					statement.setString(4, groupId);
					statement.addBatch();
				}
				statement.executeBatch();
				connection.commit();
			}
			catch (SQLException e) {
				connection.rollback();
				throw e;
			}
		}
		catch (SQLException e) {
			throw new IllegalStateException("Failed to enqueue Lovebox message", e);
		}
	}

	public boolean isPaused() {
		try (Connection c = openConnection();
				Statement s = c.createStatement();
				ResultSet rs = s.executeQuery("SELECT paused FROM sending_state WHERE id = 1")) {
			return rs.next() && rs.getBoolean(1);
		}
		catch (SQLException e) {
			throw new IllegalStateException("Failed to read pause state", e);
		}
	}

	public void setPaused(boolean paused) {
		try (Connection c = openConnection();
				PreparedStatement s = c.prepareStatement("UPDATE sending_state SET paused = ? WHERE id = 1")) {
			s.setBoolean(1, paused);
			s.executeUpdate();
		}
		catch (SQLException e) {
			throw new IllegalStateException("Failed to save pause state", e);
		}
	}

	public List<String> pendingPicturePaths() {
		try (Connection c = openConnection();
				Statement s = c.createStatement();
				ResultSet rs = s.executeQuery(
						"SELECT picture_path FROM lovebox_outbox WHERE automatic = 1 AND remote_message_id IS NULL AND picture_path IS NOT NULL")) {
			var paths = new java.util.ArrayList<String>();
			while (rs.next()) {
				paths.add(rs.getString(1));
			}
			return paths;
		}
		catch (SQLException e) {
			throw new IllegalStateException("Failed to read queued pictures", e);
		}
	}

	public void discardAutomaticPending() {
		try (Connection c = openConnection(); Statement s = c.createStatement()) {
			s.executeUpdate("DELETE FROM lovebox_outbox WHERE automatic = 1 AND remote_message_id IS NULL");
		}
		catch (SQLException e) {
			throw new IllegalStateException("Failed to discard automatic messages", e);
		}
	}

	public Optional<OutboxMessage> findActive() {
		return findFirst("remote_message_id IS NOT NULL");
	}

	public Optional<OutboxMessage> findPending() {
		return findFirst(isPaused() ? "remote_message_id IS NULL AND automatic = 0" : "remote_message_id IS NULL");
	}

	public void markSubmitted(long id, String remoteMessageId) {
		try (Connection connection = openConnection();
				PreparedStatement statement = connection.prepareStatement(
						"UPDATE lovebox_outbox SET remote_message_id = ? WHERE id = ? AND remote_message_id IS NULL")) {
			statement.setString(1, remoteMessageId);
			statement.setLong(2, id);
			if (statement.executeUpdate() != 1) {
				throw new IllegalStateException("Lovebox outbox item could not be marked submitted: " + id);
			}
		}
		catch (SQLException e) {
			throw new IllegalStateException("Failed to update Lovebox outbox", e);
		}
	}

	public void delete(long id) {
		try (Connection connection = openConnection();
				PreparedStatement statement = connection.prepareStatement("DELETE FROM lovebox_outbox WHERE id = ?")) {
			statement.setLong(1, id);
			statement.executeUpdate();
		}
		catch (SQLException e) {
			throw new IllegalStateException("Failed to remove Lovebox outbox item", e);
		}
	}

	private Optional<OutboxMessage> findFirst(String condition) {
		String sql = "SELECT id, image_base64, remote_message_id, group_id, advance_granted FROM lovebox_outbox WHERE "
				+ condition + " ORDER BY id LIMIT 1";
		try (Connection connection = openConnection();
				PreparedStatement statement = connection.prepareStatement(sql);
				ResultSet resultSet = statement.executeQuery()) {
			if (!resultSet.next()) {
				return Optional.empty();
			}
			return Optional.of(new OutboxMessage(resultSet.getLong("id"), resultSet.getString("image_base64"),
					resultSet.getString("remote_message_id"), resultSet.getString("group_id"),
					resultSet.getBoolean("advance_granted")));
		}
		catch (SQLException e) {
			throw new IllegalStateException("Failed to read Lovebox outbox", e);
		}
	}

	public boolean hasContinuation(OutboxMessage active) {
		if (active.groupId() == null)
			return false;
		try (Connection c = openConnection();
				PreparedStatement s = c.prepareStatement(
						"SELECT 1 FROM lovebox_outbox WHERE group_id = ? AND id > ? AND remote_message_id IS NULL LIMIT 1")) {
			s.setString(1, active.groupId());
			s.setLong(2, active.id());
			try (ResultSet rs = s.executeQuery()) {
				return rs.next();
			}
		}
		catch (SQLException e) {
			throw new IllegalStateException("Could not find continuation", e);
		}
	}

	public void grantAdvance(long id) {
		try (Connection c = openConnection();
				PreparedStatement s = c
					.prepareStatement("UPDATE lovebox_outbox SET advance_granted = 1 WHERE id = ?")) {
			s.setLong(1, id);
			s.executeUpdate();
		}
		catch (SQLException e) {
			throw new IllegalStateException("Could not save advancement", e);
		}
	}

	public boolean grantManualAdvance(long id, int updateId) {
		try (Connection c = openConnection()) {
			c.setAutoCommit(false);
			try (PreparedStatement seen = c.prepareStatement("INSERT OR IGNORE INTO next_updates VALUES (?)");
					PreparedStatement grant = c
						.prepareStatement("UPDATE lovebox_outbox SET advance_granted = 1 WHERE id = ?")) {
				seen.setInt(1, updateId);
				if (seen.executeUpdate() == 0) {
					c.rollback();
					return false;
				}
				grant.setLong(1, id);
				grant.executeUpdate();
				c.commit();
				return true;
			}
		}
		catch (SQLException e) {
			throw new IllegalStateException("Could not save manual advancement", e);
		}
	}

	private Connection openConnection() throws SQLException {
		return DriverManager.getConnection("jdbc:sqlite:" + databasePath());
	}

	private Path databasePath() {
		return Path.of(messageProperties.getOutboxPath()).toAbsolutePath().normalize();
	}

}
