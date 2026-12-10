package com.scrumdapp.groupservice.events

import com.scrumdapp.groupservice.services.GroupService
import com.scrumdapp.pkgs.kafka.saga.SagaEvent
import com.scrumdapp.pkgs.kafka.saga.messages.groups.AddUserToGroupsSagaEventV1
import com.scrumdapp.pkgs.kafka.saga.transaction.SagaTransaction
import org.springframework.stereotype.Component

@Component
class AddGroupUserTransactionV1(
    private val groupService: GroupService
): SagaTransaction<AddUserToGroupsSagaEventV1>(AddUserToGroupsSagaEventV1::class.java) {
    override fun execute(event: SagaEvent<AddUserToGroupsSagaEventV1>) {
        for (groupId in event.body.groupIds) {
            groupService.addGroupUser(groupId, event.body.userId)
        }
    }

    override fun compensate(event: SagaEvent<AddUserToGroupsSagaEventV1>) {
        for (groupId in event.body.groupIds) {
            groupService.deleteGroupUser(groupId, event.body.userId)
        }
    }
}