package com.kitakkun.jetwhale.demo.shared

import com.kitakkun.jetwhale.annotations.ExperimentalJetWhaleApi
import com.kitakkun.jetwhale.plugins.customviews.agent.JetWhaleCustomViewsAgentPlugin
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlin.concurrent.Volatile

/**
 * The demo's topics for Custom Views: orders to list and cancel, the change each cancel reports, and
 * a log level the host can set. An AI agent builds views over them through the plugin's MCP tools.
 */
@OptIn(ExperimentalJetWhaleApi::class)
internal fun registerDemoCustomViewsTopics(plugin: JetWhaleCustomViewsAgentPlugin) {
    val ordersChanged = plugin.declareEvent<OrderChanged>(topic = "orders/changed", description = "An order's status changed.")
    plugin.onRequest<OrderQuery, OrderList>(topic = "orders/list", description = "The demo's orders, newest first; pass a status to keep only those.") { query ->
        OrderList(items = DemoOrders.orders.filter { query.status == null || it.status == query.status })
    }
    plugin.onRequest<OrderId, Order>(topic = "order/cancel", description = "Cancels an order that has not shipped.", destructive = true) { request ->
        val cancelled = DemoOrders.cancel(request.orderId)
        ordersChanged.send(OrderChanged(orderId = cancelled.id, status = cancelled.status))
        cancelled
    }
    plugin.onEvent<String>(topic = "log/setLevel", description = "Sets the demo's log level: debug, info or warn.") { level -> demoLogLevel = level }
    plugin.onRequest<Unit, String>(topic = "log/level", description = "The demo's log level.") { demoLogLevel }
}

@Serializable
private data class OrderQuery(val status: OrderStatus? = null)

@Serializable
private data class OrderId(val orderId: String)

@Serializable
private data class OrderList(val items: List<Order>)

@Serializable
private data class Order(val id: String, val customer: String, val totalCents: Long, val status: OrderStatus, val placedAtEpochMillis: Long)

@Serializable
private enum class OrderStatus { PLACED, SHIPPED, CANCELLED }

@Serializable
private data class OrderChanged(val orderId: String, val status: OrderStatus)

/** The log level the demo's log topics read and set. */
private var demoLogLevel: String = "info"

/** The demo has no real orders; this is the state the order topics above read and change. */
private object DemoOrders {
    private val ordersMutex = Mutex()

    @Volatile
    var orders: List<Order> = listOf(
        Order(id = "A-1042", customer = "Ada Lovelace", totalCents = 12_800, status = OrderStatus.PLACED, placedAtEpochMillis = 1_764_662_400_000),
        Order(id = "A-1041", customer = "Alan Turing", totalCents = 4_500, status = OrderStatus.SHIPPED, placedAtEpochMillis = 1_764_576_000_000),
        Order(id = "A-1040", customer = "Grace Hopper", totalCents = 23_990, status = OrderStatus.PLACED, placedAtEpochMillis = 1_764_489_600_000),
        Order(id = "A-1039", customer = "Katherine Johnson", totalCents = 9_900, status = OrderStatus.CANCELLED, placedAtEpochMillis = 1_764_403_200_000),
    )
        private set

    suspend fun cancel(orderId: String): Order = ordersMutex.withLock {
        val order = orders.firstOrNull { it.id == orderId } ?: error("there is no order '$orderId'")
        check(order.status == OrderStatus.PLACED) { "order '$orderId' is ${order.status.name.lowercase()} and cannot be cancelled" }
        val cancelled = order.copy(status = OrderStatus.CANCELLED)
        orders = orders.map { if (it.id == orderId) cancelled else it }
        cancelled
    }
}
