package com.campus.data;

import org.mybatis.spring.annotation.MapperScan;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.cloud.client.discovery.EnableDiscoveryClient;

/**
 * 数据与湖仓服务（:8083）。
 *
 * <p>只读 campus_data 的 ODS/元数据表，并对 lake_job 做状态写入；不生成数据、不跑 Spark——
 * 湖仓计算由 spark/ 与 data/ 下的离线作业承担，本服务只做 Java 侧的编排与查询包装。
 */
@SpringBootApplication
@EnableDiscoveryClient
@MapperScan("com.campus.data.mapper")
public class DataApplication {

    public static void main(String[] args) {
        SpringApplication.run(DataApplication.class, args);
    }
}
