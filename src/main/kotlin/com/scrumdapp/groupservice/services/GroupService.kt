package com.scrumdapp.groupservice.services

import com.scrumdapp.groupservice.dto.CreateGroupDto
import com.scrumdapp.groupservice.dto.GroupResponseDto
import com.scrumdapp.groupservice.dto.PartialGroupResponseDto
import com.scrumdapp.groupservice.dto.PartialUserDto
import com.scrumdapp.groupservice.dto.UpdateGroupDto
import com.scrumdapp.groupservice.dto.UpdateGroupUserDto
import com.scrumdapp.groupservice.entities.GroupUsers
import com.scrumdapp.groupservice.exceptions.BadRequestException
import com.scrumdapp.groupservice.mappers.GroupMapper
import com.scrumdapp.groupservice.repositories.GroupRepository
import com.scrumdapp.groupservice.repositories.GroupUsersRepository
import com.scrumdapp.groupservice.exceptions.NotFoundException
import com.scrumdapp.groupservice.exceptions.ForbiddenException
import org.springframework.stereotype.Service
import com.scrumdapp.groupservice.repositories.GroupFeatureRepository
import com.scrumdapp.passportplugin.jwt.PassportContent
import com.scrumdapp.pkgs.kafka.KafkaService
import com.scrumdapp.pkgs.kafka.messages.groups.GroupUserAddedV1
import com.scrumdapp.pkgs.kafka.messages.groups.GroupUserUpdatedV1
import org.slf4j.LoggerFactory
import org.springframework.security.core.context.SecurityContextHolder
import org.springframework.security.oauth2.jwt.Jwt

@Service
class GroupService(
    private val groupRepository: GroupRepository,
    private val groupUsersRepository: GroupUsersRepository,
    private val groupFeatureRepository: GroupFeatureRepository,
    private val userRequestService: UserRequestService,
    private val inviteRequestService: InviteRequestService,
    private val kafkaService: KafkaService
) {

    private val logger = LoggerFactory.getLogger(this.javaClass)

    fun getAll(userId: Long): List<GroupResponseDto> {
        return groupUsersRepository.findByUserId(userId)
            .map { it.group }
            .map(GroupMapper::toResponseDto)
    }

    fun getAllPartial(userId: Long): List<PartialGroupResponseDto> {
        return groupUsersRepository.findByUserId(userId)
            .map { it.group }
            .map { GroupMapper.toPartialDto(it) }
    }

    fun getPartialUsers(groupId: Long, userId: Long): List<PartialUserDto> {
        val groupUsers = groupUsersRepository.findByGroupId(groupId)
        if (groupUsers.isEmpty() || groupUsers.find { it.userId == userId } == null) throw ForbiddenException("Insufficient permission to access this group")

        val namedUsers = fetchUsernames(groupUsers.map { it.userId })
        return namedUsers.map { user -> GroupMapper.toGroupUserResponseDto(groupId, user, groupUsers.find { it.userId == user.id}!!) }
    }

    fun getById(groupId: Long, userId: Long): GroupResponseDto {

        val groupUser = groupUsersRepository.findDistinctByUserIdAndGroupId(userId, groupId)

        if (groupUser.isEmpty()) throw ForbiddenException("Insufficient permission to access to this group")

        val group = groupUser[0].group 

        val features = groupFeatureRepository.findByGroupId(group.id)
        return GroupMapper.toResponseDto(group, features)
    }

    fun create(dto: CreateGroupDto, userId: Long): GroupResponseDto {
        val group = GroupMapper.fromCreateDto(dto, userId)
        val saved = groupRepository.save(group)

        val groupUser = GroupUsers().apply {
            this.userId = userId
            this.group = saved
        }
        groupUsersRepository.save(groupUser)

        return GroupMapper.toResponseDto(saved)
    }

    fun update(groupId: Long, dto: UpdateGroupDto, currentUserId: Long): GroupResponseDto {
        val existing = groupRepository.findById(groupId)
            .orElseThrow { NotFoundException("Group with id $groupId not found") }

        dto.background_preference?.let {
            if (!GroupBackgroundService.exists(it)) {
                throw BadRequestException("Background not found")
            }

            existing.background_preference = it

            val saved = groupRepository.save(existing)
            return GroupMapper.toResponseDto(saved)
        }

        if (existing.group_owner != currentUserId) {
            throw ForbiddenException("You are not the owner of this group")
        }

        val updated = GroupMapper.updateFromDto(existing, dto)
        val saved = groupRepository.save(updated)

        return GroupMapper.toResponseDto(saved)
    }

    fun addUser(groupId: Long, userId: Long, safetyCode: String): GroupResponseDto {
        val group = groupRepository.findById(groupId)
            .orElseThrow { NotFoundException("Group with id $groupId not found") }

        if (!validateInviteSafetyToken(safetyCode)) throw BadRequestException("Provided token is invalid")

        val exists = groupUsersRepository.existsByGroupIdAndUserId(groupId, userId)

        if (!exists) {
            val groupUser = GroupUsers().apply {
                this.userId = userId
                this.group = group
            }
            groupUsersRepository.save(groupUser)
            kafkaService.send(GroupUserAddedV1(groupId, userId, groupUser.isGhost, false))
        }

        return GroupMapper.toResponseDto(group)
    }

    fun deleteUser(groupId: Long, userId: Long, currentUserId: Long): Boolean {
        val group = groupRepository.findById(groupId)
            .orElseThrow { NotFoundException("Group with id $groupId not found") }

        if(group.group_owner != currentUserId) {
            throw ForbiddenException("You are not the owner of this group")
        }

        val groupUser = groupUsersRepository.findByGroupIdAndUser(userId, groupId).orElseThrow {
            NotFoundException("User with id $userId not found") }

        if(userId == currentUserId) {
            throw BadRequestException("You cannot delete yourself")
        }
        groupUsersRepository.delete(groupUser)

        return true
    }
    
    fun updateUser(groupId: Long, userId: Long, updateUserBody: UpdateGroupUserDto) {
        val groupUser = groupUsersRepository.findByGroupIdAndUserId(groupId, userId)
            .orElseThrow { NotFoundException("The user was not found") }

        if  (updateUserBody.is_ghost != null) {
            groupUser.isGhost = updateUserBody.is_ghost
        }

        groupUsersRepository.save(groupUser)
        kafkaService.send(GroupUserUpdatedV1(groupId, userId, groupUser.isGhost))
    }

    fun deactivate(groupId: Long, passport: PassportContent): Boolean {
        val existing = groupRepository.findById(groupId)
            .orElseThrow { NotFoundException("Group with id $groupId not found") }

        if (existing.group_owner != passport.userId) {
            throw ForbiddenException("You are not the owner of this group")
        }

        existing.is_active = false
        groupRepository.save(existing)

        return true
    }

    private fun validateInviteSafetyToken(safetyCode: String): Boolean {
        val jwt = SecurityContextHolder.getContext().authentication?.principal as? Jwt
            ?: throw IllegalStateException("Auth principal couldn't be found or isn't a valid jwt.")
        return inviteRequestService.validateInviteSafetyToken(jwt, safetyCode).valid
    }

    private fun fetchUsernames(ids: List<Long>): List<PartialUser> {
        val jwt = SecurityContextHolder.getContext().authentication?.principal as? Jwt
            ?: throw IllegalStateException("Auth principal couldn't be found or isn't a valid jwt.")
        return userRequestService.fetchUsers(jwt, ids)
    }
}