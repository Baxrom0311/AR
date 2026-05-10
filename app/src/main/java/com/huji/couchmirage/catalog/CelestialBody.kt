package com.huji.couchmirage.catalog

import android.os.Parcelable
import com.google.firebase.firestore.PropertyName
import kotlinx.parcelize.Parcelize

@Parcelize
data class CelestialBody(
    val id: String = "",
    val name: String = "",
    val category: String = "",
    val description: String = "",

    // Scientific data
    val mass: String? = null,
    val temperature: String? = null,
    val atmosphere: String? = null,
    val orbitalPeriod: Int = 0,
    val moons: Int = 0,

    // Educational data
    val discoveryDate: String? = null,
    val namedAfter: String? = null,
    val facts: List<String> = emptyList(),

    // Additional fields (synced with admin-panel)
    val parentPlanet: String? = null,
    val spectralType: String? = null,
    val luminosity: String? = null,
    val age: String? = null,

    // Media
    val images: List<String> = emptyList(),
    val modelUrl: String? = null
) : Parcelable {

    // Astronomical data — @PropertyName maps Firebase "raduis" → radius.
    // Kept out of the primary constructor so it does NOT participate in
    // data-class generated equals/hashCode/copy. Firestore still reads/writes
    // it through the annotated getter/setter.
    @get:PropertyName("raduis")
    @set:PropertyName("raduis")
    var radius: Double = 0.0
}

/**
 * Creates a copy of the [CelestialBody] with the given Firestore document id,
 * preserving the non-ctor `radius` field (which data-class `copy` would otherwise reset).
 */
fun CelestialBody.withDocId(docId: String): CelestialBody {
    val original = this
    return copy(id = docId).also { it.radius = original.radius }
}
