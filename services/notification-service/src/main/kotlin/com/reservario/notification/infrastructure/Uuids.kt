package com.reservario.notification.infrastructure

import com.reservario.platform.grpc.WireValues
import java.util.UUID
import com.reservario.contracts.common.v1.Uuid as ProtoUuid

internal fun ProtoUuid.toUuidOrNull(): UUID? = WireValues.uuidOrNull(value)

internal fun ProtoUuid.toUuid(): UUID = UUID.fromString(value)
