const std = @import("std");
const jni = @import("jni.zig");
const ops = @import("native_ops.zig");
const allocator = std.heap.page_allocator;
const Cipher = std.crypto.aead.chacha_poly.ChaCha20Poly1305;

const Value = extern union {
    z: u8,
    b: i8,
    c: u16,
    s: i16,
    i: i32,
    j: i64,
    f: f32,
    d: f64,
    l: jni.Ref,
};

pub const fromRef = ops.fromRef;
pub const asRef = ops.asRef;

pub fn same(env: jni.Env, a: u64, b: u64) bool {
    if (a == 0 or b == 0) return a == b;
    const call = jni.entry(*const fn (jni.Env, jni.Ref, jni.Ref) callconv(.c) u8, env, 24);
    return call(env, asRef(a), asRef(b)) != 0;
}

const cast = ops.cast;

fn arg(kind: u8, bits: u64) !Value {
    return switch (kind) {
        'Z' => .{ .z = @intCast(bits & 1) },
        'B' => .{ .b = cast(i8, bits) },
        'C' => .{ .c = cast(u16, bits) },
        'S' => .{ .s = cast(i16, bits) },
        'I' => .{ .i = cast(i32, bits) },
        'J' => .{ .j = cast(i64, bits) },
        'F' => .{ .f = cast(f32, bits) },
        'D' => .{ .d = cast(f64, bits) },
        'L' => .{ .l = asRef(bits) },
        else => error.InvalidCode,
    };
}

pub const Call = struct {
    index: usize,
    name: [*:0]const u8,
    descriptor: [*:0]const u8,
    params: []const u8,
    result: u8,
    mode: u8,
    symbolic_opcode: u8 = 0,
    symbolic_owner: [*:0]const u8 = "",
};

pub const Context = struct {
    env: jni.Env,
    plain: []u8 = &.{},
    owner: jni.Ref = null,
    references: std.ArrayList(u64) = .empty,
    monitors: std.ArrayList(u64) = .empty,
    member_ids: []jni.Ref = &.{},
    handles: []jni.Ref = &.{},
    runtime_name: [*:0]const u8 = "",
    runtime_method: [*:0]const u8 = "",
    runtime_class: jni.Ref = null,
    object_class: jni.Ref = null,
    resolve_id: jni.Ref = null,
    execute_id: jni.Ref = null,
    unbox_id: jni.Ref = null,
    next_sweep: usize = 16,

    pub fn open(env: jni.Env, id: u32, blob: []const u8, key: *const [32]u8) !Context {
        if (blob.len == 0) return .{ .env = env };
        if (blob.len < 37) return error.InvalidCode;
        const cipher = blob[12 .. blob.len - 16];
        const bytes = try allocator.alloc(u8, cipher.len);
        errdefer allocator.free(bytes);
        errdefer std.crypto.secureZero(u8, bytes);
        var aad: [4]u8 = undefined;
        std.mem.writeInt(u32, &aad, id, .little);
        try Cipher.decrypt(bytes, cipher, blob[blob.len - 16 ..][0..16].*, &aad, blob[0..12].*, key.*);
        const n = std.mem.readInt(u32, bytes[0..4], .little);
        if (n == 0 or n > (bytes.len - 4) / 4) return error.InvalidCode;
        var offset = 4 + @as(usize, n) * 4;
        const name = try jni.takeString(bytes, &offset);
        const runtime_name = try jni.takeString(bytes, &offset);
        const runtime_method = try jni.takeString(bytes, &offset);
        const find = jni.entry(*const fn (jni.Env, [*:0]const u8) callconv(.c) jni.Ref, env, 6);
        const owner = find(env, name) orelse return error.PendingException;
        return .{ .env = env, .plain = bytes, .owner = owner, .runtime_name = runtime_name, .runtime_method = runtime_method };
    }

    pub fn close(self: *Context) void {
        // Valid bytecode exits its synchronized blocks. Release any remaining native monitors on VM failure.
        if (self.monitors.items.len > 0) {
            const release = jni.entry(*const fn (jni.Env, jni.Ref) callconv(.c) i32, self.env, 218);
            var i = self.monitors.items.len;
            while (i > 0) {
                i -= 1;
                _ = release(self.env, asRef(self.monitors.items[i]));
            }
        }
        self.monitors.deinit(allocator);
        if (self.owner != null) {
            const drop = jni.entry(*const fn (jni.Env, jni.Ref) callconv(.c) void, self.env, 23);
            drop(self.env, self.owner);
            if (self.runtime_class != null) drop(self.env, self.runtime_class);
            if (self.object_class != null) drop(self.env, self.object_class);
        }
        if (self.plain.len > 0) {
            std.crypto.secureZero(u8, self.plain);
            allocator.free(self.plain);
        }
        self.references.deinit(allocator);
        if (self.member_ids.len > 0) allocator.free(self.member_ids);
        if (self.handles.len > 0) {
            const drop = jni.entry(*const fn (jni.Env, jni.Ref) callconv(.c) void, self.env, 22);
            for (self.handles) |handle| {
                if (handle != null) drop(self.env, handle);
            }
            allocator.free(self.handles);
        }
    }

    pub fn reserveMonitor(self: *Context) !void {
        try self.monitors.ensureUnusedCapacity(allocator, 1);
    }

    pub fn monitorIndex(self: *const Context, bits: u64) ?usize {
        var i = self.monitors.items.len;
        while (i > 0) {
            i -= 1;
            if (same(self.env, bits, self.monitors.items[i])) return i;
        }
        return null;
    }

    pub fn lookup(self: *const Context, index: u32) !Call {
        const bytes = self.plain;
        if (bytes.len < 4 or index >= std.mem.readInt(u32, bytes[0..4], .little))
            return error.InvalidCode;
        var offset: usize = std.mem.readInt(u32, bytes[4 + @as(usize, index) * 4 ..][0..4], .little);
        const name = try jni.takeString(bytes, &offset);
        const descriptor = try jni.takeString(bytes, &offset);
        if (bytes.len - offset < 3) return error.InvalidCode;
        const count = bytes[offset + 1];
        if (bytes.len - offset - 3 < count) return error.InvalidCode;
        switch (bytes[offset]) {
            0...7, 46...53, 79...86, 178...184, 188, 190, 193 => {},
            else => return error.InvalidCode,
        }
        var operation: Call = .{ .index = index, .name = name, .descriptor = descriptor, .mode = bytes[offset], .result = bytes[offset + 2], .params = bytes[offset + 3 ..][0..count] };
        if (operation.mode == 6 or operation.mode == 7) {
            offset += 3 + @as(usize, count);
            if (offset == bytes.len) return error.InvalidCode;
            operation.symbolic_opcode = bytes[offset];
            offset += 1;
            operation.symbolic_owner = try jni.takeString(bytes, &offset);
        }
        return operation;
    }

    fn typedCall(self: *const Context, comptime T: type, mode: u8, index: usize, target: jni.Ref, id: jni.Ref, args: [*]const Value) T {
        if (mode == 183) {
            const call = jni.entry(*const fn (jni.Env, jni.Ref, jni.Ref, jni.Ref, [*]const Value) callconv(.c) T, self.env, index);
            return call(self.env, target, self.owner, id, args);
        }
        const call = jni.entry(*const fn (jni.Env, jni.Ref, jni.Ref, [*]const Value) callconv(.c) T, self.env, index);
        return call(self.env, target, id, args);
    }

    fn cachedSlot(self: *Context, index: usize) !*jni.Ref {
        if (self.member_ids.len == 0) {
            const count = std.mem.readInt(u32, self.plain[0..4], .little);
            self.member_ids = try allocator.alloc(jni.Ref, count);
            @memset(self.member_ids, null);
        }
        if (index >= self.member_ids.len) return error.InvalidCode;
        return &self.member_ids[index];
    }

    // Keep these two references in the outer JNI frame, never in the per-call frame.
    fn prepareSymbols(self: *Context) !void {
        const find = jni.entry(*const fn (jni.Env, [*:0]const u8) callconv(.c) jni.Ref, self.env, 6);
        if (self.runtime_class == null)
            self.runtime_class = find(self.env, self.runtime_name) orelse return error.PendingException;
        if (self.object_class == null)
            self.object_class = find(self.env, "java/lang/Object") orelse return error.PendingException;
    }

    fn runtimeId(self: *Context, slot: *jni.Ref, signature: [*:0]const u8) !jni.Ref {
        if (slot.* == null) {
            const get = jni.entry(*const fn (jni.Env, jni.Ref, [*:0]const u8, [*:0]const u8) callconv(.c) jni.Ref, self.env, 113);
            slot.* = get(self.env, self.runtime_class, self.runtime_method, signature) orelse return error.PendingException;
        }
        return slot.*;
    }

    fn resolve(self: *Context, operation: Call) !jni.Ref {
        if (self.handles.len == 0) {
            self.handles = try allocator.alloc(jni.Ref, std.mem.readInt(u32, self.plain[0..4], .little));
            @memset(self.handles, null);
        }
        const slot = &self.handles[operation.index];
        if (slot.* != null) return slot.*;
        const env = self.env;
        const id = try self.runtimeId(&self.resolve_id, "(Ljava/lang/Class;ILjava/lang/String;Ljava/lang/String;Ljava/lang/String;)Ljava/lang/invoke/MethodHandle;");
        const string = jni.entry(*const fn (jni.Env, [*:0]const u8) callconv(.c) jni.Ref, env, 167);
        const owner = string(env, operation.symbolic_owner) orelse return error.PendingException;
        const name = string(env, operation.name) orelse return error.PendingException;
        const descriptor = string(env, operation.descriptor) orelse return error.PendingException;
        const args = [_]Value{ .{ .l = self.owner }, .{ .i = operation.symbolic_opcode }, .{ .l = owner }, .{ .l = name }, .{ .l = descriptor } };
        const call = jni.entry(*const fn (jni.Env, jni.Ref, jni.Ref, [*]const Value) callconv(.c) jni.Ref, env, 116);
        const local = call(env, self.runtime_class, id, &args);
        if (jni.hasException(env)) return error.PendingException;
        if (local == null) return error.InvalidCode;
        const keep = jni.entry(*const fn (jni.Env, jni.Ref) callconv(.c) jni.Ref, env, 21);
        slot.* = keep(env, local) orelse return error.PendingException;
        return slot.*;
    }

    fn symbolic(self: *Context, operation: Call, values: []const u64) !?u64 {
        if (operation.symbolic_opcode == 192 or operation.symbolic_opcode == 193) {
            if (values.len != 1) return error.InvalidCode;
            if (values[0] == 0) return 0;
        }
        const env = self.env;
        const handle = try self.resolve(operation);
        const longs = jni.entry(*const fn (jni.Env, i32) callconv(.c) jni.Ref, env, 180);
        const objects = jni.entry(*const fn (jni.Env, i32, jni.Ref, jni.Ref) callconv(.c) jni.Ref, env, 172);
        const set_longs = jni.entry(*const fn (jni.Env, jni.Ref, i32, i32, [*]const u64) callconv(.c) void, env, 212);
        const set_object = jni.entry(*const fn (jni.Env, jni.Ref, i32, jni.Ref) callconv(.c) void, env, 174);
        const count: i32 = @intCast(values.len);
        const raw = longs(env, count) orelse return error.PendingException;
        const refs = objects(env, count, self.object_class, null) orelse return error.PendingException;
        if (count != 0) {
            set_longs(env, raw, 0, count, values.ptr);
            if (jni.hasException(env)) return error.PendingException;
        }
        for (operation.params, values, 0..) |kind, value, i| {
            if (kind != 'L' or value == 0) continue;
            set_object(env, refs, @intCast(i), asRef(value));
            if (jni.hasException(env)) return error.PendingException;
        }
        const execute = try self.runtimeId(&self.execute_id, "(Ljava/lang/invoke/MethodHandle;[J[Ljava/lang/Object;)Ljava/lang/Object;");
        const call = jni.entry(*const fn (jni.Env, jni.Ref, jni.Ref, [*]const Value) callconv(.c) jni.Ref, env, 116);
        const args = [_]Value{ .{ .l = handle }, .{ .l = raw }, .{ .l = refs } };
        const boxed = call(env, self.runtime_class, execute, &args);
        if (jni.hasException(env)) return error.PendingException;
        if (operation.result == 'V') return null;
        if (operation.result == 'L') return fromRef(boxed);
        if (boxed == null) return error.InvalidCode;
        const unbox = try self.runtimeId(&self.unbox_id, "(Ljava/lang/Object;C)J");
        const call_long = jni.entry(*const fn (jni.Env, jni.Ref, jni.Ref, [*]const Value) callconv(.c) i64, env, 134);
        const result_args = [_]Value{ .{ .l = boxed }, .{ .c = operation.result } };
        return @bitCast(call_long(env, self.runtime_class, unbox, &result_args));
    }

    fn method(self: *Context, operation: Call, values: []const u64) !?u64 {
        var args: [255]Value = undefined;
        for (operation.params, values, 0..) |kind, value, i| args[i] = try arg(kind, value);
        if (operation.mode == 2) {
            if (operation.params.len == 0 or operation.params[0] != 'L' or operation.result != 'V')
                return error.InvalidCode;
            try self.construct(operation.name, operation.descriptor, args[0].l, args[1..].ptr);
            return null;
        }
        const mode = operation.mode;
        const instance = mode == 182 or mode == 183;
        if (instance and (operation.params.len == 0 or operation.params[0] != 'L')) return error.InvalidCode;
        const target = if (instance) try ops.receiver(self.env, self.owner, values[0]) else self.owner;
        const params: [*]const Value = if (instance) args[1..].ptr else &args;
        const base: usize = switch (mode) {
            182 => 36,
            183 => 66,
            else => 116,
        };
        const cached = try self.cachedSlot(operation.index);
        var id = cached.*;
        if (id == null) {
            const get = jni.entry(*const fn (jni.Env, jni.Ref, [*:0]const u8, [*:0]const u8) callconv(.c) jni.Ref, self.env, if (instance) 33 else 113);
            id = get(self.env, self.owner, operation.name, operation.descriptor) orelse return error.PendingException;
            cached.* = id;
        }
        return switch (operation.result) {
            'L' => ops.bits(jni.Ref, self.typedCall(jni.Ref, mode, base, target, id, params)),
            'Z' => ops.bits(u8, self.typedCall(u8, mode, base + 3, target, id, params)),
            'B' => ops.bits(i8, self.typedCall(i8, mode, base + 6, target, id, params)),
            'C' => ops.bits(u16, self.typedCall(u16, mode, base + 9, target, id, params)),
            'S' => ops.bits(i16, self.typedCall(i16, mode, base + 12, target, id, params)),
            'I' => ops.bits(i32, self.typedCall(i32, mode, base + 15, target, id, params)),
            'J' => ops.bits(i64, self.typedCall(i64, mode, base + 18, target, id, params)),
            'F' => ops.bits(f32, self.typedCall(f32, mode, base + 21, target, id, params)),
            'D' => ops.bits(f64, self.typedCall(f64, mode, base + 24, target, id, params)),
            'V' => blk: {
                self.typedCall(void, mode, base + 27, target, id, params);
                break :blk null;
            },
            else => error.InvalidCode,
        };
    }

    pub fn invoke(self: *Context, operation: Call, values: []const u64) !?u64 {
        if (values.len != operation.params.len) return error.InvalidCode;
        if ((operation.mode == 6 or operation.mode == 7) and self.object_class == null)
            try self.prepareSymbols();
        const push = jni.entry(*const fn (jni.Env, i32) callconv(.c) i32, self.env, 19);
        const pop = jni.entry(*const fn (jni.Env, jni.Ref) callconv(.c) jni.Ref, self.env, 20);
        if (operation.result == 'L') {
            const ensure = jni.entry(*const fn (jni.Env, i32) callconv(.c) i32, self.env, 26);
            if (ensure(self.env, @intCast(self.references.items.len + 4)) != 0) return error.PendingException;
        }
        if (push(self.env, 16) != 0) return error.PendingException;
        var popped = false;
        defer if (!popped) {
            _ = pop(self.env, null);
        };
        const result: ?u64 = switch (operation.result) {
            'L', 'Z', 'B', 'C', 'S', 'I', 'J', 'F', 'D', 'V' => switch (operation.mode) {
                0...2, 182...184 => try self.method(operation, values),
                3, 4 => try ops.string(self.env, if (operation.mode == 4) "" else operation.name),
                5, 193 => try ops.ownTypeOperation(self.env, self.owner, operation.mode, values),
                6, 7 => try self.symbolic(operation, values),
                46...53, 79...86, 188, 190 => try ops.arrayOp(self.env, operation.mode, operation.descriptor, values),
                178...181 => try ops.fieldOp(self.env, self.owner, operation.mode, operation.name, operation.descriptor,
                    values, try self.cachedSlot(operation.index)),
                else => return error.InvalidCode,
            },
            else => return error.InvalidCode,
        };
        if (jni.hasException(self.env)) return error.PendingException;
        if (operation.result == 'L') {
            var reference = asRef(result orelse return error.InvalidCode);
            if (operation.mode == 1 or operation.mode == 7) {
                const allocate = jni.entry(*const fn (jni.Env, jni.Ref) callconv(.c) jni.Ref, self.env, 27);
                reference = allocate(self.env, reference orelse return error.InvalidCode);
                if (jni.hasException(self.env)) return error.PendingException;
            }
            const ref = pop(self.env, reference);
            popped = true;
            if (jni.hasException(self.env)) return error.PendingException;
            return fromRef(ref);
        }
        return result;
    }

    fn construct(self: *const Context, name: [*:0]const u8, desc: [*:0]const u8, receiver: jni.Ref, args: [*]const Value) !void {
        if (receiver == null) return error.InvalidCode;
        const find = jni.entry(*const fn (jni.Env, [*:0]const u8) callconv(.c) jni.Ref, self.env, 6);
        const owner = find(self.env, name) orelse return error.PendingException;
        const get = jni.entry(*const fn (jni.Env, jni.Ref, [*:0]const u8, [*:0]const u8) callconv(.c) jni.Ref, self.env, 33);
        const ctor = get(self.env, owner, "<init>", desc) orelse return error.PendingException;
        const call = jni.entry(*const fn (jni.Env, jni.Ref, jni.Ref, jni.Ref, [*]const Value) callconv(.c) void, self.env, 93);
        call(self.env, receiver, owner, ctor, args);
        if (jni.hasException(self.env)) return error.PendingException;
    }

    // 在循环中及时释放 JNI 产生且已经离开栈与局部槽的引用，入参由 JVM 管理。
    pub fn remember(self: *Context, bits: u64, locals: []const u64, stack: []const u64) !void {
        if (bits == 0) return;
        if (std.mem.indexOfScalar(u64, self.references.items, bits) == null)
            try self.references.append(allocator, bits);
        if (self.references.items.len < self.next_sweep) return;
        const drop = jni.entry(*const fn (jni.Env, jni.Ref) callconv(.c) void, self.env, 23);
        var i: usize = 0;
        while (i < self.references.items.len) {
            const ref = self.references.items[i];
            if (std.mem.indexOfScalar(u64, locals, ref) != null or std.mem.indexOfScalar(u64, stack, ref) != null or std.mem.indexOfScalar(u64, self.monitors.items, ref) != null) {
                i += 1;
            } else {
                drop(self.env, asRef(ref));
                _ = self.references.swapRemove(i);
            }
        }
        self.next_sweep = @max(16, self.references.items.len * 2);
    }
};
