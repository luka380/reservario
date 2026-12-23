package com.reservario.ordering

import org.springframework.jdbc.datasource.DelegatingDataSource
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Proxy
import java.sql.Connection
import java.util.concurrent.atomic.AtomicInteger
import javax.sql.DataSource

/** Counts the statements prepared through it, for tests about how many queries something takes. */
class CountingDataSource(
    target: DataSource,
) : DelegatingDataSource(target) {
    private val prepared = AtomicInteger()

    fun countStatements(work: () -> Unit): Int {
        prepared.set(0)
        work()
        return prepared.get()
    }

    override fun getConnection(): Connection {
        val connection = super.getConnection()
        return Proxy.newProxyInstance(
            Connection::class.java.classLoader,
            arrayOf(Connection::class.java),
        ) { _, method, arguments ->
            if (method.name == "prepareStatement") prepared.incrementAndGet()
            try {
                method.invoke(connection, *arguments.orEmpty())
            } catch (e: InvocationTargetException) {
                throw e.targetException
            }
        } as Connection
    }
}
