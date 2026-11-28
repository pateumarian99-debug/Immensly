package com.immensly.axml

/**
 * Chunk type constants from the Android binary resource/XML format
 * (frameworks/base/libs/androidfw/include/androidfw/ResourceTypes.h, AOSP, Apache-2.0).
 * This is a public, documented wire format - these constants are not derived from any
 * third-party app, only from the published Android platform source.
 */
internal object ResChunkTypes {
    const val RES_NULL_TYPE = 0x0000
    const val RES_STRING_POOL_TYPE = 0x0001
    const val RES_XML_TYPE = 0x0003

    const val RES_XML_START_NAMESPACE_TYPE = 0x0100
    const val RES_XML_END_NAMESPACE_TYPE = 0x0101
    const val RES_XML_START_ELEMENT_TYPE = 0x0102
    const val RES_XML_END_ELEMENT_TYPE = 0x0103
    const val RES_XML_CDATA_TYPE = 0x0104
    const val RES_XML_RESOURCE_MAP_TYPE = 0x0180

    const val TYPE_STRING = 0x03
    const val TYPE_REFERENCE = 0x01

    const val SORTED_FLAG = 1 shl 0
    const val UTF8_FLAG = 1 shl 8
}
