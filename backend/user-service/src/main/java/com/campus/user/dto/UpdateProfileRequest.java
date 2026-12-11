package com.campus.user.dto;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

/**
 * 更新本人资料入参（API 契约 §2.2），至少一项。
 */
public class UpdateProfileRequest {

    @Size(max = 50, message = "nickname 最多 50 字")
    private String nickname;

    @Size(max = 200, message = "signature 最多 200 字")
    private String signature;

    private Long avatarFileId;

    @Pattern(regexp = "^1[3-9]\\d{9}$", message = "phone 格式非法")
    private String phone;

    @Email(message = "email 格式非法")
    private String email;

    public boolean isEmpty() {
        return nickname == null && signature == null && avatarFileId == null && phone == null && email == null;
    }

    public String getNickname() { return nickname; }
    public void setNickname(String nickname) { this.nickname = nickname; }
    public String getSignature() { return signature; }
    public void setSignature(String signature) { this.signature = signature; }
    public Long getAvatarFileId() { return avatarFileId; }
    public void setAvatarFileId(Long avatarFileId) { this.avatarFileId = avatarFileId; }
    public String getPhone() { return phone; }
    public void setPhone(String phone) { this.phone = phone; }
    public String getEmail() { return email; }
    public void setEmail(String email) { this.email = email; }
}
