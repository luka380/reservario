package com.reservario.identity.api

import com.google.protobuf.Empty
import com.reservario.contracts.common.v1.PageInfo
import com.reservario.contracts.identity.v1.AssignRoleRequest
import com.reservario.contracts.identity.v1.AuthTokens
import com.reservario.contracts.identity.v1.AuthenticateRequest
import com.reservario.contracts.identity.v1.CatalogRequest
import com.reservario.contracts.identity.v1.ChangePasswordRequest
import com.reservario.contracts.identity.v1.FindUserRequest
import com.reservario.contracts.identity.v1.IdentityServiceGrpcKt
import com.reservario.contracts.identity.v1.JwkKey
import com.reservario.contracts.identity.v1.Jwks
import com.reservario.contracts.identity.v1.ListUsersRequest
import com.reservario.contracts.identity.v1.ListUsersResponse
import com.reservario.contracts.identity.v1.RefreshRequest
import com.reservario.contracts.identity.v1.RegisterCustomerRequest
import com.reservario.contracts.identity.v1.RequestEmailChangeRequest
import com.reservario.contracts.identity.v1.RequestPasswordResetRequest
import com.reservario.contracts.identity.v1.ResetPasswordRequest
import com.reservario.contracts.identity.v1.RestaurantScope
import com.reservario.contracts.identity.v1.RevokeRequest
import com.reservario.contracts.identity.v1.RevokeRoleRequest
import com.reservario.contracts.identity.v1.RoleDefinition
import com.reservario.contracts.identity.v1.UpdateProfileRequest
import com.reservario.contracts.identity.v1.UserProfile
import com.reservario.contracts.identity.v1.UserSummary
import com.reservario.contracts.identity.v1.VerifyEmailRequest
import com.reservario.identity.application.AccountService
import com.reservario.identity.application.AuthenticatedSession
import com.reservario.identity.application.AuthenticationService
import com.reservario.identity.application.ClientContext
import com.reservario.identity.application.IdentityQueryService
import com.reservario.identity.application.Profile
import com.reservario.identity.application.RoleAdminService
import com.reservario.identity.domain.ScopeType
import com.reservario.platform.core.error.DomainError
import com.reservario.platform.grpc.WireValues
import com.reservario.platform.grpc.mapDomainErrors
import com.reservario.platform.security.PermissionEvaluator
import org.springframework.stereotype.Component
import java.time.Instant
import java.util.UUID
import com.reservario.contracts.common.v1.Uuid as ProtoUuid
import com.reservario.contracts.identity.v1.PermissionCatalog as ProtoCatalog

@Component
class IdentityGrpcService(
    private val authentication: AuthenticationService,
    private val queries: IdentityQueryService,
    private val roleAdmin: RoleAdminService,
    private val accounts: AccountService,
    private val caller: CallerResolver,
    private val permissions: PermissionEvaluator,
) : IdentityServiceGrpcKt.IdentityServiceCoroutineImplBase() {
    override suspend fun registerCustomer(request: RegisterCustomerRequest): AuthTokens =
        mapDomainErrors {
            val session =
                authentication.registerCustomer(
                    email = request.email,
                    password = request.password,
                    displayName = request.displayName,
                    phone = request.phone.ifBlank { null },
                )
            accounts.sendVerification(session.user.id)
            session.toProto()
        }

    override suspend fun authenticate(request: AuthenticateRequest): AuthTokens =
        mapDomainErrors {
            authentication
                .authenticate(
                    email = request.email,
                    password = request.password,
                    client = ClientContext(request.userAgent.ifBlank { null }, request.ip.ifBlank { null }),
                ).toProto()
        }

    override suspend fun refresh(request: RefreshRequest): AuthTokens =
        mapDomainErrors {
            authentication
                .refresh(
                    rawToken = request.refreshToken,
                    client = ClientContext(request.userAgent.ifBlank { null }, request.ip.ifBlank { null }),
                    attemptId = request.attemptId.ifBlank { null },
                ).toProto()
        }

    override suspend fun revoke(request: RevokeRequest): Empty =
        mapDomainErrors {
            val userId = if (request.allSessions) caller.require().subject else null
            authentication.revoke(request.refreshToken.ifBlank { null }, userId, request.allSessions)
            Empty.getDefaultInstance()
        }

    override suspend fun getJwks(request: Empty): Jwks =
        mapDomainErrors {
            Jwks
                .newBuilder()
                .addAllKeys(
                    queries.jwks().map { key ->
                        JwkKey
                            .newBuilder()
                            .setKid(key.kid)
                            .setKty("RSA")
                            .setAlg("RS256")
                            .setUse("sig")
                            .setN(key.modulus)
                            .setE(key.exponent)
                            .build()
                    },
                ).build()
        }

    override suspend fun getPermissionCatalog(request: CatalogRequest): ProtoCatalog =
        mapDomainErrors {
            val view = queries.catalog(request.knownPermVersion)
            ProtoCatalog
                .newBuilder()
                .setPermVersion(view.permVersion)
                .setUnchanged(view.unchanged)
                .addAllRoles(
                    view.roles.map { (role, permissions) ->
                        RoleDefinition
                            .newBuilder()
                            .setKey(role)
                            .setName(role)
                            .addAllPermissions(permissions.sorted())
                            .build()
                    },
                ).build()
        }

    override suspend fun getMe(request: Empty): UserProfile = mapDomainErrors { queries.profileOf(caller.require().subject).toProto() }

    override suspend fun requestPasswordReset(request: RequestPasswordResetRequest): Empty =
        mapDomainErrors {
            accounts.requestPasswordReset(request.email)
            Empty.getDefaultInstance()
        }

    override suspend fun resetPassword(request: ResetPasswordRequest): Empty =
        mapDomainErrors {
            accounts.resetPassword(request.token, request.newPassword)
            Empty.getDefaultInstance()
        }

    override suspend fun changePassword(request: ChangePasswordRequest): Empty =
        mapDomainErrors {
            val token = caller.require()
            accounts.changePassword(token.subject, token.sessionId, request.currentPassword, request.newPassword)
            Empty.getDefaultInstance()
        }

    override suspend fun sendVerificationEmail(request: Empty): Empty =
        mapDomainErrors {
            accounts.sendVerification(caller.require().subject)
            Empty.getDefaultInstance()
        }

    override suspend fun verifyEmail(request: VerifyEmailRequest): Empty =
        mapDomainErrors {
            accounts.verifyEmail(request.token)
            Empty.getDefaultInstance()
        }

    override suspend fun updateProfile(request: UpdateProfileRequest): UserProfile =
        mapDomainErrors {
            val userId = caller.require().subject
            accounts.updateProfile(userId, request.displayName, request.phone)
            queries.profileOf(userId).toProto()
        }

    override suspend fun requestEmailChange(request: RequestEmailChangeRequest): Empty =
        mapDomainErrors {
            accounts.requestEmailChange(caller.require().subject, request.newEmail, request.currentPassword)
            Empty.getDefaultInstance()
        }

    /** An id and a name, for one address the caller already knows. There is no listing everybody. */
    override suspend fun findUser(request: FindUserRequest): UserSummary =
        mapDomainErrors {
            val restaurantId = request.restaurantId.toUuid() ?: throw DomainError.Invalid("restaurantId", "Obavezan")
            permissions.require(caller.require(), "staff:manage", restaurantId)
            val user = queries.findConfirmed(request.email)
            UserSummary
                .newBuilder()
                .setId(protoUuid(user.id))
                .setDisplayName(user.displayName)
                .build()
        }

    override suspend fun listUsers(request: ListUsersRequest): ListUsersResponse =
        mapDomainErrors {
            val restaurantId = request.restaurantId.toUuid() ?: throw DomainError.Invalid("restaurantId", "Obavezan")
            permissions.require(caller.require(), "user:manage", restaurantId)
            val found = queries.usersAt(restaurantId)
            ListUsersResponse
                .newBuilder()
                .addAllUsers(found.map { it.toProto() })
                .setPage(
                    PageInfo
                        .newBuilder()
                        .setTotal(found.size)
                        .setHasMore(false)
                        .build(),
                ).build()
        }

    override suspend fun assignRole(request: AssignRoleRequest): Empty =
        mapDomainErrors {
            roleAdmin.assign(
                caller = caller.require(),
                userId = request.userId.toUuid() ?: throw DomainError.Invalid("userId", "Obavezan"),
                roleKey = request.roleKey,
                scopeType = scopeTypeOf(request.scopeType),
                scopeId = request.scopeId.toUuid(),
                expiresAt = if (request.hasExpiresAt()) Instant.ofEpochSecond(request.expiresAt.seconds) else null,
            )
            Empty.getDefaultInstance()
        }

    override suspend fun revokeRole(request: RevokeRoleRequest): Empty =
        mapDomainErrors {
            roleAdmin.revoke(
                caller = caller.require(),
                userId = request.userId.toUuid() ?: throw DomainError.Invalid("userId", "Obavezan"),
                roleKey = request.roleKey,
                scopeType = scopeTypeOf(request.scopeType),
                scopeId = request.scopeId.toUuid(),
            )
            Empty.getDefaultInstance()
        }

    // ---- mapping -----------------------------------------------------------

    private fun scopeTypeOf(raw: String): ScopeType =
        runCatching { ScopeType.valueOf(raw) }
            .getOrElse { throw DomainError.Invalid("scopeType", "Nepoznat opseg: $raw") }

    private fun ProtoUuid.toUuid(): UUID? = WireValues.uuidOrNull(value)

    private fun protoUuid(value: UUID) = ProtoUuid.newBuilder().setValue(value.toString()).build()

    private fun AuthenticatedSession.toProto(): AuthTokens =
        AuthTokens
            .newBuilder()
            .setAccessToken(accessToken)
            .setRefreshToken(refreshToken)
            .setExpiresInSeconds(expiresInSeconds)
            .setProfile(Profile(user, assignments, permVersion).toProto())
            .build()

    private fun Profile.toProto(): UserProfile =
        UserProfile
            .newBuilder()
            .setId(protoUuid(user.id))
            .setEmail(user.email)
            .setDisplayName(user.displayName)
            .setPhone(user.phone.orEmpty())
            .setPermVersion(permVersion)
            .setEmailVerified(user.emailVerified)
            .addAllScopes(
                assignments
                    .groupBy { it.scopeId }
                    .map { (scopeId, grants) ->
                        RestaurantScope
                            .newBuilder()
                            .apply { scopeId?.let { setRestaurantId(protoUuid(it)) } }
                            .addAllRoles(grants.map { it.roleKey }.sorted())
                            .build()
                    },
            ).build()
}
