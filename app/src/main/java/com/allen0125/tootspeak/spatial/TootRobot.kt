package com.allen0125.tootspeak.spatial

import com.pico.spatial.core.ecs.CollisionComponent
import com.pico.spatial.core.ecs.AccessibilityComponent
import com.pico.spatial.core.ecs.InteractableComponent
import com.pico.spatial.core.ecs.resource.PhysicsMaterialResource
import com.pico.spatial.core.ecs.resource.ShapeResource
import com.pico.spatial.core.ecs.Entity
import com.pico.spatial.core.ecs.ModelComponent
import com.pico.spatial.core.ecs.TransformComponent
import com.pico.spatial.core.ecs.resource.BlendingMode
import com.pico.spatial.core.ecs.resource.MeshResource
import com.pico.spatial.core.ecs.resource.PhysicallyBasedMaterial
import com.pico.spatial.core.math.Color4
import com.pico.spatial.core.math.Vector3
import kotlin.math.sin

internal fun Entity.place(x: Float, y: Float, z: Float) {
    components[TransformComponent::class.java]?.setPosition(Vector3(x, y, z))
}

/** A tabletop robot assembled in metres; eyes, visor and antenna sit in front of its shell. */
internal class TootRobot : Entity() {
    private val sphere = MeshResource.createSphere(1f)
    private fun paint(r: Float, g: Float, b: Float) =
        PhysicallyBasedMaterial.create(BlendingMode.OPAQUE).apply { setBaseColor(Color4(r, g, b, 1f)) }
    private val shell = paint(.88f, .96f, .90f)
    private val ink = paint(.045f, .12f, .17f)
    private val mint = paint(.25f, .93f, .76f)
    private val peach = paint(1f, .48f, .37f)
    private fun part(parent: Entity, mat: PhysicallyBasedMaterial, pos: Vector3, size: Vector3): Entity =
        Entity().also {
            it.components[ModelComponent::class.java] = ModelComponent(sphere, mat)
            it.components[TransformComponent::class.java]?.apply {
                setPosition(pos)
                setScaleVector(size)
            }
            parent.addChild(it)
        }
    private val head = Entity().also { addChild(it) }
    private val mouth: Entity
    init {
        components[AccessibilityComponent::class.java] = AccessibilityComponent("啾啾，口语教练")
        components[InteractableComponent::class.java] = InteractableComponent()
        components[CollisionComponent::class.java] = CollisionComponent(
            collisionShape = listOf(ShapeResource.createSphere(radius = .125f)),
            physicsMaterial = PhysicsMaterialResource(),
        )
        part(this, mint, Vector3(0f, -.067f, 0f), Vector3(.064f, .067f, .05f))
        for (side in listOf(-1f, 1f)) {
            part(this, shell, Vector3(side * .07f, -.065f, 0f), Vector3(.021f, .034f, .023f))
            part(this, ink, Vector3(side * .037f, -.131f, .012f), Vector3(.033f, .016f, .03f))
        }
        part(head, shell, Vector3(0f), Vector3(.109f, .084f, .075f))
        part(head, ink, Vector3(0f, 0f, .054f), Vector3(.086f, .052f, .027f))
        for (side in listOf(-1f, 1f)) {
            part(head, mint, Vector3(side * .034f, .007f, .079f), Vector3(.01f, .016f, .005f))
            part(head, peach, Vector3(side * .061f, -.013f, .072f), Vector3(.009f, .005f, .005f))
        }
        mouth = part(head, mint, Vector3(0f, -.018f, .079f), Vector3(.013f, .004f, .004f))
        part(head, ink, Vector3(0f, .093f, 0f), Vector3(.006f, .018f, .006f))
        part(head, peach, Vector3(0f, .116f, 0f), Vector3(.016f))
        pose(null, 0.0)
    }

    fun pose(state: VoiceState?, time: Double) {
        val talk = state == VoiceState.SPEAKING
        val bob = sin(time * if (talk) 6.0 else 2.0).toFloat()
        head.place(0f, .039f + .004f * bob, if (state == VoiceState.LISTENING) .012f else 0f)
        mouth.components[TransformComponent::class.java]?.setScaleVector(
            Vector3(.013f, if (talk) .009f + .005f * bob else .003f, .004f))
    }
}
