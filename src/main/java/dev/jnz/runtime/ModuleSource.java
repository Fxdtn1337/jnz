package dev.jnz.runtime;

import java.io.IOException;
import java.io.InputStream;

class ModuleSource {
    private final String target;
    private final int group;
    final ModuleIndex index;

    ModuleSource(String target, int group) throws IOException {
        this(target, group, ModuleIndex.read(ResourcePaths.moduleIndex(target, group)));
    }

    // 离线核验使用待检 JAR 中已核对的索引，并从同一 ZipFile 读取分片。
    ModuleSource(String target, int group, ModuleIndex index) {
        this.target = target;
        this.group = group;
        this.index = index;
    }

    InputStream chunk(int index) throws IOException {
        return PackedResources.require(ResourcePaths.chunk(target, group, index));
    }

    String label() { return target + "/" + group; }
}
