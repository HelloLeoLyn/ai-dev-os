package com.aidevos.orchestrator.persistence.postgresql;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import javax.sql.DataSource;

import com.aidevos.orchestrator.outbox.JdbcConnectionContext;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.core.io.Resource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

@Component
@ConditionalOnProperty(prefix = "aidevos.persistence", name = "type", havingValue = "postgresql")
public class PostgresDocumentStore {
	private final DataSource dataSource;
	private final ObjectMapper mapper;

	public PostgresDocumentStore(DataSource dataSource, ObjectMapper mapper) {
		this.dataSource=dataSource; this.mapper=mapper; migrate();
	}

	public void put(String type, String id, Object payload, String secondaryKey) {
		String sql = "INSERT INTO repository_documents(repository_type,entity_id,payload,secondary_key) "
			+ "VALUES (?,?,?::jsonb,?) ON CONFLICT(repository_type,entity_id) DO UPDATE SET "
			+ "payload=EXCLUDED.payload,secondary_key=EXCLUDED.secondary_key,updated_at=CURRENT_TIMESTAMP";
		Connection connection = JdbcConnectionContext.current(dataSource);
		try (PreparedStatement statement = connection.prepareStatement(sql)) {
			statement.setString(1,type); statement.setString(2,id);
			statement.setString(3,mapper.writeValueAsString(payload)); statement.setString(4,secondaryKey);
			statement.executeUpdate();
		}
		catch (Exception exception) { throw failure("save", type, exception); }
		finally { JdbcConnectionContext.release(connection, dataSource); }
	}
	public void putVersioned(String type,String id,Object payload,String secondaryKey,long version){
		String sql="INSERT INTO repository_documents(repository_type,entity_id,payload,secondary_key,version) VALUES (?,?,?::jsonb,?,?) ON CONFLICT(repository_type,entity_id) DO UPDATE SET payload=EXCLUDED.payload,secondary_key=EXCLUDED.secondary_key,version=EXCLUDED.version,updated_at=CURRENT_TIMESTAMP";
		Connection connection=JdbcConnectionContext.current(dataSource); try(PreparedStatement statement=connection.prepareStatement(sql)){statement.setString(1,type);statement.setString(2,id);statement.setString(3,mapper.writeValueAsString(payload));statement.setString(4,secondaryKey);statement.setLong(5,version);statement.executeUpdate();}catch(Exception e){throw failure("save versioned",type,e);}finally{JdbcConnectionContext.release(connection,dataSource);}
	}
	public boolean updateIfVersionMatches(String type,String id,Object payload,long expectedVersion) {
		String sql="UPDATE repository_documents SET payload=?::jsonb, version=?, updated_at=CURRENT_TIMESTAMP WHERE repository_type=? AND entity_id=? AND (payload->>'version')::bigint=?";
		Connection connection=JdbcConnectionContext.current(dataSource); try(PreparedStatement statement=connection.prepareStatement(sql)){statement.setString(1,mapper.writeValueAsString(payload));statement.setLong(2,expectedVersion+1);statement.setString(3,type);statement.setString(4,id);statement.setLong(5,expectedVersion);return statement.executeUpdate()==1;}catch(Exception e){throw failure("compare-and-swap",type,e);}finally{JdbcConnectionContext.release(connection,dataSource);}
	}

	public <T> T get(String type, String id, Class<T> valueType) {
		String sql="SELECT payload::text FROM repository_documents WHERE repository_type=? AND entity_id=?";
		Connection connection = JdbcConnectionContext.current(dataSource);
		try (PreparedStatement statement = connection.prepareStatement(sql)) {
			statement.setString(1,type); statement.setString(2,id);
			try (ResultSet result=statement.executeQuery()) {
				return result.next() ? mapper.readValue(result.getString(1), valueType) : null;
			}
		}
		catch (Exception exception) { throw failure("read", type, exception); }
		finally { JdbcConnectionContext.release(connection, dataSource); }
	}

	public <T> List<T> all(String type, Class<T> valueType) {
		return select(type, null, valueType);
	}

	public <T> List<T> allBySecondary(String type, String secondaryKey, Class<T> valueType) {
		return select(type, secondaryKey, valueType);
	}

	private <T> List<T> select(String type, String secondaryKey, Class<T> valueType) {
		String sql="SELECT payload::text FROM repository_documents WHERE repository_type=?"
			+ (secondaryKey == null ? "" : " AND secondary_key=?")
			+ " ORDER BY created_at,entity_id";
		Connection connection = JdbcConnectionContext.current(dataSource);
		try (PreparedStatement statement = connection.prepareStatement(sql)) {
			statement.setString(1,type);
			if (secondaryKey != null) statement.setString(2, secondaryKey);
			List<T> values=new ArrayList<>();
			try (ResultSet result=statement.executeQuery()) {
				while(result.next()) values.add(mapper.readValue(result.getString(1),valueType));
			}
			return values;
		}
		catch (Exception exception) { throw failure("list", type, exception); }
		finally { JdbcConnectionContext.release(connection, dataSource); }
	}

	public void freezePlanVersion(String versionKey, String hash) {
		String insert = "INSERT INTO plan_version_freezes(version_key,snapshot_hash) VALUES (?,?) "
			+ "ON CONFLICT(version_key) DO NOTHING";
		try (Connection connection = dataSource.getConnection()) {
			connection.setAutoCommit(false);
			try (PreparedStatement statement = connection.prepareStatement(insert)) {
				statement.setString(1, versionKey); statement.setString(2, hash);
				statement.executeUpdate();
			}
			try (PreparedStatement statement = connection.prepareStatement(
					"SELECT snapshot_hash FROM plan_version_freezes WHERE version_key=?")) {
				statement.setString(1, versionKey);
				try (ResultSet result = statement.executeQuery()) {
					if (!result.next() || !hash.equals(result.getString(1))) {
						throw new IllegalStateException("Plan version content is frozen: " + versionKey);
					}
				}
			}
			connection.commit();
		}
		catch (Exception exception) { throw failure("freeze", "plan-version", exception); }
	}

	public void delete(String type,String id) {
		Connection connection = JdbcConnectionContext.current(dataSource);
		try (PreparedStatement statement = connection.prepareStatement(
				"DELETE FROM repository_documents WHERE repository_type=? AND entity_id=?")) {
			statement.setString(1,type); statement.setString(2,id); statement.executeUpdate();
		}
		catch(SQLException exception) { throw failure("delete",type,exception); }
		finally { JdbcConnectionContext.release(connection, dataSource); }
	}

	private void migrate() {
		try {
			Resource[] migrations = new PathMatchingResourcePatternResolver()
				.getResources("classpath*:/db/migration/V*.sql");
			Arrays.sort(migrations, Comparator.comparingInt(this::migrationVersion));
			if (migrations.length == 0) throw new IllegalStateException("Persistence migrations are missing");
			try(Connection connection=dataSource.getConnection(); var statement=connection.createStatement()) {
				statement.execute("CREATE TABLE IF NOT EXISTS schema_migrations (version INTEGER PRIMARY KEY, name VARCHAR(255) NOT NULL, applied_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP)");
				for (Resource migration : migrations) {
					int version = migrationVersion(migration);
					try (PreparedStatement applied = connection.prepareStatement(
							"SELECT 1 FROM schema_migrations WHERE version=?")) {
						applied.setInt(1, version);
						try (ResultSet result = applied.executeQuery()) {
							if (result.next()) continue;
						}
					}
					try (var input = migration.getInputStream()) {
						String sql = new String(input.readAllBytes(), StandardCharsets.UTF_8);
						connection.setAutoCommit(false);
						statement.execute(sql);
						try (PreparedStatement record = connection.prepareStatement(
								"INSERT INTO schema_migrations(version,name) VALUES (?,?)")) {
							record.setInt(1, version); record.setString(2, migration.getFilename());
							record.executeUpdate();
						}
						connection.commit();
						connection.setAutoCommit(true);
					}
				}
			}
		}
		catch(IOException|SQLException exception) { throw failure("migrate","schema",exception); }
	}

	private int migrationVersion(Resource migration) {
		String name = migration.getFilename();
		if (name == null || !name.matches("V[0-9]+__.+\\.sql")) {
			throw new IllegalStateException("Invalid persistence migration name: " + name);
		}
		return Integer.parseInt(name.substring(1, name.indexOf("__")));
	}

	/**
	 * Read-only readiness probe: every migration bundled with the application
	 * must have an entry in schema_migrations. Returns false while the schema
	 * is being initialized or whenever the check cannot run.
	 */
	public boolean migrationsComplete() {
		try {
			Resource[] migrations = new PathMatchingResourcePatternResolver()
				.getResources("classpath*:/db/migration/V*.sql");
			if (migrations.length == 0) {
				return false;
			}
			try (Connection connection = dataSource.getConnection();
					PreparedStatement statement = connection.prepareStatement(
						"SELECT version FROM schema_migrations");
					ResultSet result = statement.executeQuery()) {
				Set<Integer> applied = new HashSet<>();
				while (result.next()) {
					applied.add(result.getInt(1));
				}
				for (Resource migration : migrations) {
					if (!applied.contains(migrationVersion(migration))) {
						return false;
					}
				}
				return true;
			}
		}
		catch (IOException | SQLException exception) {
			return false;
		}
	}

	/** Performs a live, read-only database round trip for readiness. */
	public boolean databaseAvailable() {
		try (Connection connection = dataSource.getConnection();
				PreparedStatement statement = connection.prepareStatement("SELECT 1");
				ResultSet result = statement.executeQuery()) {
			return result.next() && result.getInt(1) == 1;
		}
		catch (SQLException exception) {
			return false;
		}
	}

	private IllegalStateException failure(String operation,String type,Exception cause) {
		Throwable root = cause;
		while (root.getCause() != null) root = root.getCause();
		String detail = root.getMessage() == null ? "" : root.getMessage()
			.replaceAll("(?i)(password|authorization|proxy-authorization|token|secret)\\s*[:=]\\s*[^\\s,;]+", "$1=[REDACTED]");
		return new IllegalStateException("PostgreSQL repository failed to " + operation + " " + type
			+ "; exceptionType=" + root.getClass().getName() + "; rootCause=" + detail, cause);
	}
}
