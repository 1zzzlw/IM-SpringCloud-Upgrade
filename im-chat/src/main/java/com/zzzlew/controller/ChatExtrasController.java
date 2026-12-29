package com.zzzlew.controller;

import com.zzzlew.domain.vo.GroupInviteResult;
import com.zzzlew.domain.vo.MessageVO;
import com.zzzlew.result.Result;
import com.zzzlew.server.ChatExtrasService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

@RestController
@RequiredArgsConstructor
public class ChatExtrasController {
    private final ChatExtrasService extras;

    @GetMapping({"/conversation/linkableGroups", "/conversation/ownedGroups"})
    public Result<List<Map<String, String>>> linkableGroups() {
        return Result.success(extras.linkableGroups());
    }

    @GetMapping("/message/{id}/replies")
    public Result<List<MessageVO>> replies(@PathVariable Long id, @RequestParam(required = false) Long before) {
        return Result.success(extras.replies(id, before));
    }

    @GetMapping("/message/{id}/fileVersions")
    public Result<List<Map<String, Object>>> fileVersions(@PathVariable Long id) {
        return Result.success(extras.versions(id));
    }

    @GetMapping("/conversation/moment/{momentId}/join")
    public Result<Map<String, String>> joinState(@PathVariable Long momentId) {
        return Result.success(extras.joinState(momentId));
    }

    @PostMapping("/conversation/moment/{momentId}/join")
    public Result<Map<String, String>> requestJoin(@PathVariable Long momentId) {
        return Result.success(extras.requestJoin(momentId));
    }

    @GetMapping("/conversation/{groupId}/momentJoinRequests")
    public Result<List<Map<String, Object>>> pendingJoins(@PathVariable String groupId) {
        return Result.success(extras.pendingJoins(groupId));
    }

    @PostMapping("/conversation/{groupId}/momentJoinRequests/{applicantId}")
    public Result<GroupInviteResult> decideJoin(@PathVariable String groupId, @PathVariable Long applicantId,
                                     @RequestParam boolean approved) {
        return Result.success(extras.decideJoin(groupId, applicantId, approved));
    }
}
