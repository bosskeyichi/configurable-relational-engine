package com.campus.auth.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.campus.auth.entity.SysPermission;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;

@Mapper
public interface SysPermissionMapper extends BaseMapper<SysPermission> {

    /** 按角色取权限点编码（权限点级鉴权 L2 与前端菜单依赖）。 */
    @Select("""
            SELECT p.code FROM sys_permission p
              JOIN sys_role_permission rp ON rp.permission_id = p.id
             WHERE rp.role_code = #{roleCode}
             ORDER BY p.code
            """)
    List<String> selectCodesByRole(@Param("roleCode") String roleCode);

    @Select("SELECT COUNT(1) FROM sys_permission WHERE code = #{code}")
    int countByCode(@Param("code") String code);

    @Select("SELECT id FROM sys_permission WHERE code = #{code}")
    Long selectIdByCode(@Param("code") String code);
}
