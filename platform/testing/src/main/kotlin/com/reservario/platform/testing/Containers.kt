package com.reservario.platform.testing

import org.flywaydb.core.Flyway
import org.testcontainers.containers.GenericContainer
import org.testcontainers.kafka.KafkaContainer
import org.testcontainers.mongodb.MongoDBContainer
import org.testcontainers.postgresql.PostgreSQLContainer
import org.testcontainers.utility.DockerImageName
import javax.sql.DataSource

/**
 * One container per backing service, started on first use and shared by the whole test run. The
 * images match deploy/docker-compose.yml.
 */
object Containers {
    val postgres: PostgreSQLContainer by lazy {
        PostgreSQLContainer(DockerImageName.parse("postgres:17.12-alpine"))
            .withDatabaseName("reservario_test")
            .withUsername("reservario")
            .withPassword("reservario")
            .also { it.start() }
    }

    val mongo: MongoDBContainer by lazy {
        ownMongo()
    }

    val redis: GenericContainer<*> by lazy {
        ownRedis()
    }

    val kafka: KafkaContainer by lazy {
        KafkaContainer(DockerImageName.parse("apache/kafka:4.4.0")).also { it.start() }
    }

    /** One of its own, for a test that takes it away. */
    fun ownRedis(): GenericContainer<*> =
        GenericContainer(DockerImageName.parse("redis:7.4.12-alpine")).withExposedPorts(REDIS_PORT).also { it.start() }

    fun ownMongo(): MongoDBContainer = MongoDBContainer(DockerImageName.parse("mongo:7.0.50")).also { it.start() }

    /**
     * Runs [block] while [container] takes connections and never answers, which is worse than being
     * gone: a refused connection at least fails at once.
     */
    fun <T> whileHung(
        container: GenericContainer<*>,
        block: () -> T,
    ): T {
        val docker = container.dockerClient
        docker.pauseContainerCmd(container.containerId).exec()
        try {
            return block()
        } finally {
            docker.unpauseContainerCmd(container.containerId).exec()
        }
    }

    fun redisHost(): String = redis.host

    fun redisPort(): Int = redis.getMappedPort(REDIS_PORT)

    /**
     * A schema-isolated DataSource. Each test class gets its own PostgreSQL schema so classes
     * cannot see each other's rows while still sharing one container.
     */
    fun dataSource(schema: String): DataSource {
        val ds = org.postgresql.ds.PGSimpleDataSource()
        ds.setUrl(postgres.jdbcUrl)
        ds.user = postgres.username
        ds.password = postgres.password
        // public is on the path so schema-isolated tests can see database-wide extensions,
        // which is also how a service sees them when it owns its own database.
        ds.currentSchema = "$schema,public"
        createSchema(schema)
        return ds
    }

    private fun createSchema(schema: String) {
        val ds = org.postgresql.ds.PGSimpleDataSource()
        ds.setUrl(postgres.jdbcUrl)
        ds.user = postgres.username
        ds.password = postgres.password
        ds.connection.use { connection ->
            connection.createStatement().use { it.execute("CREATE SCHEMA IF NOT EXISTS \"$schema\"") }
        }
    }

    /** Runs the given migration locations against an isolated schema and returns its DataSource. */
    fun migrated(
        schema: String,
        vararg locations: String,
    ): DataSource {
        val ds = dataSource(schema)
        Flyway
            .configure()
            .dataSource(ds)
            .schemas(schema)
            .defaultSchema(schema)
            .initSql("SET search_path TO \"$schema\", public")
            .locations(*locations)
            .load()
            .migrate()
        return ds
    }

    private const val REDIS_PORT = 6379
}
