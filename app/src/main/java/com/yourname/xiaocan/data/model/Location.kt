package com.yourname.xiaocan.data.model

import com.yourname.xiaocan.data.db.LocationEntity

/**
 * 地址实体（多地址管理）—— 对应 xiaochan 项目的 LocationEntity
 */
data class Location(
    val id: Long = 0,
    val name: String,               // 别名，如"家"、"公司"
    val latitude: String,           // 纬度，如 "39.904200"
    val longitude: String,          // 经度，如 "116.407400"
    val cityCode: Int = 110101,     // 城市码（默认示例：北京市东城区）
    val enabled: Boolean = true,    // 是否启用
    val orderIndex: Int = 0,        // 排序
)

fun Location.toEntity(): LocationEntity = LocationEntity(
    id = id,
    name = name,
    latitude = latitude,
    longitude = longitude,
    cityCode = cityCode,
    enabled = enabled,
    orderIndex = orderIndex
)

fun LocationEntity.toModel(): Location = Location(
    id = id,
    name = name,
    latitude = latitude,
    longitude = longitude,
    cityCode = cityCode,
    enabled = enabled,
    orderIndex = orderIndex
)
