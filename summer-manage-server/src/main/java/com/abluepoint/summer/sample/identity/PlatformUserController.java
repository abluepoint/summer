package com.abluepoint.summer.sample.identity;

import static com.abluepoint.summer.sample.identity.LocalConsoleIdentityClaims.localSubject;

import com.abluepoint.summer.mvc.annotation.Field;
import com.abluepoint.summer.mvc.api.RawResponse;
import com.abluepoint.summer.common.error.SummerException;
import com.abluepoint.summer.sample.error.SampleTransportReturnCode;
import com.abluepoint.summer.sample.identity.AuthUserService.PersonalProfile;
import com.abluepoint.summer.sample.identity.AuthUserService.SecurityContacts;
import jakarta.servlet.http.HttpServletRequest;
import java.util.List;
import java.util.Map;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

@RestController
@RequestMapping("/api/v1/platform/users")
class PlatformUserController {
    private final AuthUserService users;
    private final AuthUserRepository accounts;
    private final PersonalAvatarService avatars;
    private final PersonalIdentityVerification verification;
    private final ObjectProvider<SessionIndexService> sessions;

    PlatformUserController(AuthUserService users, AuthUserRepository accounts, PersonalAvatarService avatars,
                           PersonalIdentityVerification verification, ObjectProvider<SessionIndexService> sessions) {
        this.users = users;
        this.accounts = accounts;
        this.avatars = avatars;
        this.verification = verification;
        this.sessions = sessions;
    }

    @Field(param = "username", style = "platformAccountNameStyle")
    @PreAuthorize("hasAuthority('SCOPE_platform.capabilities.read')")
    @GetMapping("/{username}/profile")
    ResponseEntity<PersonalProfile<PersonalDetails>> profile(@PathVariable String username) {
        return privateResponse(users.managedProfile(username));
    }

    @Field(param = "username", style = "platformAccountNameStyle")
    @Field(param = "nickname", style = "personalProfileTextStyle", nullable = true)
    @Field(param = "region", style = "personalProfileTextStyle", nullable = true)
    @Field(param = "location", style = "personalProfileTextStyle", nullable = true)
    @Field(param = "address", style = "personalProfileTextStyle", nullable = true)
    @Field(param = "bio", style = "personalProfileTextStyle", nullable = true)
    @PreAuthorize("hasAuthority('SCOPE_platform.capabilities.write')")
    @PutMapping("/{username}/profile")
    ResponseEntity<PersonalProfile<PersonalDetails>> saveProfile(@PathVariable String username, @RequestBody PersonalDetails details) {
        return privateResponse(users.saveManagedProfile(username, details));
    }

    @Field(param = "username", style = "platformAccountNameStyle")
    @RawResponse
    @PreAuthorize("hasAuthority('SCOPE_platform.capabilities.read')")
    @GetMapping("/{username}/avatar")
    ResponseEntity<byte[]> avatar(@PathVariable String username) {
        return avatars.readManaged(username).map(image -> imageResponse(image.type(), image.bytes()))
                .orElseGet(() -> ResponseEntity.noContent().cacheControl(CacheControl.noStore()).build());
    }

    @Field(param = "username", style = "platformAccountNameStyle")
    @PreAuthorize("hasAuthority('SCOPE_platform.capabilities.write')")
    @PostMapping(value = "/{username}/avatar", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    ResponseEntity<Map<String, Boolean>> uploadAvatar(@PathVariable String username, @RequestPart("file") MultipartFile file) {
        avatars.uploadManaged(username, file);
        return privateResponse(Map.of("uploaded", true));
    }

    @Field(param = "username", style = "platformAccountNameStyle")
    @PreAuthorize("hasAuthority('SCOPE_platform.capabilities.write')")
    @DeleteMapping("/{username}/avatar")
    ResponseEntity<Map<String, Boolean>> deleteAvatar(@PathVariable String username) {
        avatars.deleteManaged(username);
        return privateResponse(Map.of("deleted", true));
    }

    @Field(param = "username", style = "platformAccountNameStyle")
    @PreAuthorize("hasAuthority('SCOPE_platform.capabilities.read')")
    @GetMapping("/{username}/contacts")
    ResponseEntity<SecurityContacts> contacts(@PathVariable String username) {
        return privateResponse(users.managedContacts(username));
    }

    @Field(param = "username", style = "platformAccountNameStyle")
    @Field(param = "securityPhone", name = "安全手机", style = "personalSecurityPhoneStyle", nullable = true)
    @Field(param = "securityEmail", name = "安全邮箱", style = "personalSecurityEmailStyle", nullable = true)
    @PreAuthorize("hasAuthority('SCOPE_platform.capabilities.write')")
    @PutMapping("/{username}/contacts")
    ResponseEntity<SecurityContacts> saveContacts(@PathVariable String username, @RequestBody SecurityContacts contacts) {
        return privateResponse(users.saveManagedContacts(username, contacts));
    }

    @Field(param = "username", style = "platformAccountNameStyle")
    @Field(param = "newPassword", name = "新密码", style = "personalNewPasswordStyle")
    @PreAuthorize("hasAuthority('SCOPE_platform.capabilities.write')")
    @PostMapping("/{username}/password")
    ResponseEntity<Map<String, Boolean>> resetPassword(@PathVariable String username, @RequestBody PasswordReset reset) {
        users.resetManagedPassword(username, reset.newPassword());
        return privateResponse(Map.of("changed", true));
    }

    @Field(param = "username", style = "platformAccountNameStyle")
    @PreAuthorize("hasAuthority('SCOPE_platform.capabilities.read')")
    @GetMapping("/{username}/sessions")
    ResponseEntity<SessionIndexPage> sessions(@PathVariable String username, HttpServletRequest request) {
        var account = AuthUserService.requireExisting(accounts.findByUsername(username));
        var index = sessions.getIfAvailable();
        return privateResponse(index == null ? new SessionIndexPage("UNAVAILABLE", List.of())
                : index.managedSessions(account.username(), account.credentialRevision(), request));
    }

    @Field(param = "username", style = "platformAccountNameStyle")
    @Field(param = "reference", style = "sessionReferenceStyle")
    @PreAuthorize("hasAuthority('SCOPE_platform.capabilities.write')")
    @DeleteMapping("/{username}/sessions/{reference}")
    ResponseEntity<SessionIndexOperation> revokeSession(@PathVariable String username, @PathVariable String reference) {
        var account = AuthUserService.requireExisting(accounts.findByUsername(username));
        var index = sessions.getIfAvailable();
        if (index == null)
            throw SummerException.withMessage(SampleTransportReturnCode.SESSION_STORE_UNAVAILABLE, "登录会话服务暂不可用");
        return privateResponse(index.revokePersonal(reference, account.username()));
    }

    @PreAuthorize("hasAuthority('SCOPE_platform.capabilities.read')")
    @GetMapping("/identity-verification")
    ResponseEntity<List<PersonalIdentityVerification.QueueItem>> identityQueue() {
        return privateResponse(verification.queue());
    }

    @Field(param = "username", style = "platformAccountNameStyle")
    @PreAuthorize("hasAuthority('SCOPE_platform.capabilities.read')")
    @GetMapping("/{username}/identity-verification")
    ResponseEntity<PersonalIdentityVerification.Review> identityReview(@PathVariable String username) {
        return privateResponse(verification.review(username));
    }

    @Field(param = "username", style = "platformAccountNameStyle")
    @Field(param = "revision", style = "requestLongParameterStyle")
    @Field(param = "side", style = "identityDocumentSideStyle")
    @RawResponse
    @PreAuthorize("hasAuthority('SCOPE_platform.capabilities.read')")
    @GetMapping("/{username}/identity-verification/{revision}/documents/{side}")
    ResponseEntity<byte[]> identityDocument(@PathVariable String username, @PathVariable long revision,
                                            @PathVariable String side) {
        var document = verification.document(username, revision, side);
        return imageResponse(document.type(), document.bytes());
    }

    @Field(param = "username", style = "platformAccountNameStyle")
    @Field(param = "revision", style = "identityReviewRevisionStyle")
    @Field(param = "legalName", name = "法定姓名", style = "enterpriseNameStyle")
    @Field(param = "identityBirthDate", name = "身份证出生日期", style = "enterpriseDateStyle")
    @Field(param = "identityNumber", name = "身份证号码", style = "identityNumberStyle")
    @Field(param = "identityAddress", name = "身份证地址", style = "identityReviewTextStyle")
    @PreAuthorize("hasAuthority('SCOPE_platform.capabilities.write')")
    @PostMapping("/{username}/identity-verification/approve")
    ResponseEntity<PersonalIdentityVerification.Review> approveIdentity(@PathVariable String username,
            @RequestBody PersonalIdentityVerification.Approval approval, Authentication actor) {
        return privateResponse(verification.approve(username, localSubject(actor), approval));
    }

    @Field(param = "username", style = "platformAccountNameStyle")
    @Field(param = "revision", style = "identityReviewRevisionStyle")
    @Field(param = "rejectionReason", name = "退回原因", style = "identityReviewTextStyle")
    @PreAuthorize("hasAuthority('SCOPE_platform.capabilities.write')")
    @PostMapping("/{username}/identity-verification/reject")
    ResponseEntity<PersonalIdentityVerification.Review> rejectIdentity(@PathVariable String username,
            @RequestBody PersonalIdentityVerification.Rejection rejection, Authentication actor) {
        return privateResponse(verification.reject(username, localSubject(actor), rejection));
    }

    private static <T> ResponseEntity<T> privateResponse(T body) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(body);
    }

    private static ResponseEntity<byte[]> imageResponse(MediaType type, byte[] bytes) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).contentType(type)
                .header("X-Content-Type-Options", "nosniff").body(bytes);
    }

    record PasswordReset(String newPassword) {
        @Override public String toString() { return "PasswordReset[redacted]"; }
    }
}
