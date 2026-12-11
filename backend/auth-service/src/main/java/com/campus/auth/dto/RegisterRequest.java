package com.campus.auth.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

/**
 * 注册入参（API 契约 §1.1）。
 */
public class RegisterRequest {

    @NotBlank(message = "account 不能为空")
    @Pattern(regexp = "^[A-Za-z0-9]{6,20}$", message = "account 必须为 6-20 位数字或字母")
    private String account;

    @NotBlank(message = "password 不能为空")
    @Pattern(regexp = "^(?=.*[A-Za-z])(?=.*[0-9])[!-~]{8,32}$", message = "password 必须 8-32 位且同时包含字母与数字")
    private String password;

    @NotBlank(message = "name 不能为空")
    @Size(min = 2, max = 50, message = "name 长度必须 2-50 字")
    private String name;

    @NotBlank(message = "roleCode 不能为空")
    private String roleCode;

    /**
     * 学号，可选。
     *
     * <p>只有管理员创建学生账号时才允许带：自助注册若能自带学号，任何人填别人的学号
     * 注册后 SELF 数据范围就直接指向那个学生，画像被看光。自助注册不传即「未绑定」，
     * 后续由管理端补绑。
     */
    private Long studentId;

    public String getAccount() {
        return account;
    }

    public void setAccount(String account) {
        this.account = account;
    }

    public String getPassword() {
        return password;
    }

    public void setPassword(String password) {
        this.password = password;
    }

    public String getName() {
        return name;
    }

    public void setName(String name) {
        this.name = name;
    }

    public String getRoleCode() {
        return roleCode;
    }

    public void setRoleCode(String roleCode) {
        this.roleCode = roleCode;
    }

    public Long getStudentId() {
        return studentId;
    }

    public void setStudentId(Long studentId) {
        this.studentId = studentId;
    }
}
