package com.reservario.restaurant

import com.google.protobuf.ByteString
import com.reservario.contracts.restaurant.v1.AddPhotoRequest
import com.reservario.contracts.restaurant.v1.FloorPlanRequest
import com.reservario.contracts.restaurant.v1.GetPhotoRequest
import com.reservario.contracts.restaurant.v1.GetRestaurantRequest
import com.reservario.contracts.restaurant.v1.ListRestaurantsRequest
import com.reservario.contracts.restaurant.v1.RetirePhotoRequest
import com.reservario.contracts.restaurant.v1.UpdateRestaurantRequest
import com.reservario.restaurant.RestaurantWorld.Companion.auth
import com.reservario.restaurant.RestaurantWorld.Companion.proto
import com.reservario.restaurant.RestaurantWorld.Companion.refusal
import com.reservario.restaurant.RestaurantWorld.House
import io.grpc.Status
import kotlinx.coroutines.runBlocking
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.util.UUID
import javax.imageio.ImageIO
import kotlin.test.Test
import kotlin.test.assertEquals
import com.reservario.contracts.common.v1.Uuid as ProtoUuid

/** Opening a restaurant here, describing it, and deciding when the public may see it. */
class OpeningRestaurantIT : RestaurantServiceIT() {
    private fun update(
        house: House,
        version: Int = 0,
        change: UpdateRestaurantRequest.Builder.() -> Unit,
    ) = runBlocking {
        world.restaurants.updateRestaurant(
            UpdateRestaurantRequest
                .newBuilder()
                .setId(house.proto)
                .setExpectedVersion(version)
                .apply(change)
                .build(),
            auth(house.token),
        )
    }

    private fun bySlug(slug: String) = GetRestaurantRequest.newBuilder().setSlug(slug).build()

    @Test
    fun `a new owner's restaurant is a draft that only they can see`() =
        runBlocking<Unit> {
            val slug = "novi-${UUID.randomUUID().toString().takeLast(8)}"
            val owner = UUID.randomUUID()
            val house = world.open(owner, TestIdentity.token(owner), slug)

            val seenByOwner = world.restaurants.getRestaurant(bySlug(slug), auth(TestIdentity.token(owner)))

            assertEquals("DRAFT", seenByOwner.status)
            assertEquals(Status.Code.NOT_FOUND, refusal { world.restaurants.getRestaurant(bySlug(slug)) })
            assertEquals(
                Status.Code.NOT_FOUND,
                refusal { world.restaurants.getRestaurant(bySlug(slug), auth(TestIdentity.token())) },
            )
            assertEquals(
                Status.Code.NOT_FOUND,
                refusal { world.restaurants.getFloorPlan(FloorPlanRequest.newBuilder().setRestaurantId(house.proto).build()) },
            )
            assertEquals(listOf("restaurant.created", "restaurant.changed"), eventsOf(house))
        }

    @Test
    fun `opening one takes a confirmed address`() {
        val token = TestIdentity.token(emailVerified = false)

        assertEquals(Status.Code.ALREADY_EXISTS, refusal { world.open(token = token) })
    }

    @Test
    fun `one account may have five restaurants and no more`() =
        runBlocking<Unit> {
            val owner = UUID.randomUUID()
            val token = TestIdentity.token(owner)
            repeat(5) { world.open(owner, token) }

            assertEquals(Status.Code.ALREADY_EXISTS, refusal { world.open(owner, token) })
        }

    @Test
    fun `an address somebody else has is refused as taken`() =
        runBlocking<Unit> {
            val slug = "ista-${UUID.randomUUID().toString().takeLast(8)}"
            world.open(slug = slug)

            assertEquals(Status.Code.ALREADY_EXISTS, refusal { world.open(slug = slug) })
            assertEquals(Status.Code.INVALID_ARGUMENT, refusal { world.open(slug = "Šaran & sin") })
        }

    @Test
    fun `it can go public once there is a table and an open evening`() =
        runBlocking<Unit> {
            val owner = UUID.randomUUID()
            val house = world.open(owner, TestIdentity.token(owner))

            assertEquals(Status.Code.ALREADY_EXISTS, refusal { update(house) { status = "ACTIVE" } })
            world.table(house, "T1")
            assertEquals(Status.Code.ALREADY_EXISTS, refusal { update(house) { status = "ACTIVE" } })
            world.openEveryEvening(house)
            val published = update(house) { status = "ACTIVE" }

            assertEquals("ACTIVE", published.status)
            assertEquals("ACTIVE", world.restaurants.getRestaurant(bySlug(published.slug)).status)
            assertEquals("SUSPENDED", update(house, published.version) { status = "SUSPENDED" }.status)
        }

    @Test
    fun `guests find a restaurant by its name or its city, with or without the accents`() =
        runBlocking<Unit> {
            val house = world.open(slug = "potraga-${UUID.randomUUID().toString().takeLast(8)}")
            world.table(house, "T1")
            world.openEveryEvening(house)
            val name = "Ćošak ${UUID.randomUUID()}"
            update(house) {
                this.name = name
                city = "Čačak"
                status = "ACTIVE"
            }

            suspend fun found(query: String) =
                world.restaurants
                    .listRestaurants(ListRestaurantsRequest.newBuilder().setQuery(query).build())
                    .restaurantsList
                    .any { it.name == name }

            assertEquals(true, found(name.replace("Ćošak", "cosak")))
            assertEquals(true, found("čačak"))
            assertEquals(true, found("CACAK"))
            assertEquals(false, found("Kragujevac"))
            assertEquals(false, found("%"))
        }

    @Test
    fun `a status an owner may not set is refused`() =
        runBlocking<Unit> {
            val house = world.open()

            assertEquals(Status.Code.INVALID_ARGUMENT, refusal { update(house) { status = "NONSENSE" } })
            assertEquals(
                Status.Code.PERMISSION_DENIED,
                refusal { update(house.copy(token = house.tokenFor("MANAGER"))) { status = "RETIRED" } },
            )
        }

    @Test
    fun `an owner can close for good, and then nothing about it changes any more`() =
        runBlocking<Unit> {
            val me = UUID.randomUUID()
            val house = world.open(me, TestIdentity.token(me))

            val closed = update(house) { status = "RETIRED" }

            assertEquals("RETIRED", closed.status)
            assertEquals("restaurant.changed", eventsOf(house).last())
            val mine = ListRestaurantsRequest.newBuilder().setMine(true).build()
            world.open(me, TestIdentity.token(me))
            val listed = world.restaurants.listRestaurants(mine, auth(house.token)).restaurantsList
            assertEquals(listOf("DRAFT", "RETIRED"), listed.map { it.status }, "its history and receipts are still theirs")
            assertEquals(Status.Code.ALREADY_EXISTS, refusal { update(house, closed.version) { status = "ACTIVE" } })
            assertEquals(Status.Code.ALREADY_EXISTS, refusal { update(house, closed.version) { name = "Opet mi" } })
        }

    @Test
    fun `a tax number is kept as it is written, and has to look like one`() =
        runBlocking<Unit> {
            val house = world.open()

            val saved = update(house) { taxNumber = " 100-234.567 " }

            assertEquals("100-234.567", saved.taxNumber)
            assertEquals(Status.Code.INVALID_ARGUMENT, refusal { update(house, saved.version) { taxNumber = "PIB: ?" } })
            assertEquals("", update(house, saved.version) { taxNumber = "" }.taxNumber)
        }

    @Test
    fun `a detail sent empty is cleared and one left out stays`() =
        runBlocking<Unit> {
            val house = world.open()
            val filled =
                update(house) {
                    phone = "+381 11 123 456"
                    city = "Beograd"
                }

            val cleared = update(house, filled.version) { phone = "" }

            assertEquals("", cleared.phone)
            assertEquals("Beograd", cleared.city)
        }

    @Test
    fun `my restaurants are those I own and those I work at`() =
        runBlocking<Unit> {
            val me = UUID.randomUUID()
            val owned = world.open(me, TestIdentity.token(me))
            val job = world.open()
            world.open()
            val token = TestIdentity.token(me, scopes = listOf(job.id to listOf("SERVER")))

            val mine = world.restaurants.listRestaurants(ListRestaurantsRequest.newBuilder().setMine(true).build(), auth(token))

            assertEquals(setOf(owned.id.toString(), job.id.toString()), mine.restaurantsList.map { it.id.value }.toSet())
            assertEquals(
                Status.Code.UNAUTHENTICATED,
                refusal { world.restaurants.listRestaurants(ListRestaurantsRequest.newBuilder().setMine(true).build()) },
            )
        }

    // ---- photos ------------------------------------------------------------

    private suspend fun addPhoto(
        house: House,
        content: ByteArray,
        token: String = house.token,
    ) = world.restaurants.addPhoto(
        AddPhotoRequest
            .newBuilder()
            .setRestaurantId(house.proto)
            .setCaption("Bašta")
            .setContent(ByteString.copyFrom(content))
            .build(),
        auth(token),
    )

    @Test
    fun `a photo is served as what its bytes say it is`() =
        runBlocking<Unit> {
            val house = world.open()
            val photo = addPhoto(house, PNG)
            val request =
                GetPhotoRequest
                    .newBuilder()
                    .setRestaurantId(house.proto)
                    .setId(photo.id)
                    .build()

            assertEquals("image/png", world.restaurants.getPhoto(request).contentType)
            assertEquals(Status.Code.INVALID_ARGUMENT, refusal { addPhoto(house, PNG.copyOf(8) + "<script>".toByteArray()) })
            assertEquals(Status.Code.PERMISSION_DENIED, refusal { addPhoto(house, PNG, house.tokenFor("SERVER")) })

            world.restaurants.retirePhoto(
                RetirePhotoRequest
                    .newBuilder()
                    .setRestaurantId(house.proto)
                    .setId(photo.id)
                    .build(),
                auth(house.token),
            )
            assertEquals(Status.Code.NOT_FOUND, refusal { world.restaurants.getPhoto(request) })
        }

    @Test
    fun `there is room for eight photos`() =
        runBlocking<Unit> {
            val house = world.open()
            repeat(8) { addPhoto(house, PNG) }

            assertEquals(Status.Code.ALREADY_EXISTS, refusal { addPhoto(house, PNG) })
        }

    @Test
    fun `a value that is not an id is the caller's mistake`() {
        val request = GetRestaurantRequest.newBuilder().setId(ProtoUuid.newBuilder().setValue("abc")).build()

        assertEquals(Status.Code.INVALID_ARGUMENT, refusal { world.restaurants.getRestaurant(request) })
    }

    private companion object {
        val PNG: ByteArray =
            ByteArrayOutputStream()
                .also { ImageIO.write(BufferedImage(8, 6, BufferedImage.TYPE_INT_RGB), "png", it) }
                .toByteArray()
    }
}
