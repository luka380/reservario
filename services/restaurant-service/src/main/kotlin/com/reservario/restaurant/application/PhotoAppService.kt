package com.reservario.restaurant.application

import com.reservario.platform.core.error.DomainError
import com.reservario.platform.core.id.Uuid7
import com.reservario.platform.security.AccessToken
import com.reservario.platform.security.PermissionEvaluator
import com.reservario.restaurant.domain.ImageType
import com.reservario.restaurant.infrastructure.Photo
import com.reservario.restaurant.infrastructure.PhotoContent
import com.reservario.restaurant.infrastructure.PhotoRepository
import com.reservario.restaurant.infrastructure.RestaurantRepository
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.util.UUID

/** The pictures on a restaurant's public page. */
@Service
class PhotoAppService(
    private val restaurants: RestaurantRepository,
    private val photos: PhotoRepository,
    private val permissions: PermissionEvaluator,
) {
    @Transactional(readOnly = true)
    fun list(restaurantId: UUID): List<Photo> = photos.list(restaurantId)

    @Transactional(readOnly = true)
    fun content(
        restaurantId: UUID,
        id: UUID,
    ): PhotoContent = photos.content(restaurantId, id) ?: throw DomainError.NotFound("photo", id.toString())

    @Transactional
    fun add(
        caller: AccessToken,
        restaurantId: UUID,
        caption: String?,
        content: ByteArray,
    ): Photo {
        permissions.require(caller, "restaurant:write", restaurantId)
        if (content.isEmpty()) throw DomainError.Invalid("content", "Izaberite sliku")
        if (content.size > MAX_BYTES) throw DomainError.Invalid("content", "Slika može imati najviše 2 MB")
        if (caption.orEmpty().length > MAX_CAPTION) throw DomainError.Invalid("caption", "Opis je predugačak")
        val type = ImageType.of(content) ?: throw DomainError.Invalid("content", "Slika mora biti JPEG, PNG ili WebP")
        restaurants.lock(restaurantId)
        if (photos.list(restaurantId).size >= MAX_PHOTOS) {
            throw DomainError.Conflict("Najviše $MAX_PHOTOS slika. Uklonite neku pa dodajte novu.")
        }
        val photo = Photo(Uuid7.generate(), caption)
        photos.insert(restaurantId, photo, type, content)
        return photo
    }

    @Transactional
    fun retire(
        caller: AccessToken,
        restaurantId: UUID,
        id: UUID,
    ) {
        permissions.require(caller, "restaurant:write", restaurantId)
        if (!photos.retire(restaurantId, id)) throw DomainError.NotFound("photo", id.toString())
    }

    private companion object {
        const val MAX_BYTES = 2 * 1024 * 1024
        const val MAX_CAPTION = 120
        const val MAX_PHOTOS = 8
    }
}
