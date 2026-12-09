package io.blaster.cli;

import java.io.IOException;
import java.lang.foreign.Arena;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.Linker;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.StructLayout;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.VarHandle;
import java.nio.file.Files;
import java.nio.file.Path;

import static java.lang.foreign.MemoryLayout.PathElement.groupElement;
import static java.lang.foreign.ValueLayout.ADDRESS;
import static java.lang.foreign.ValueLayout.JAVA_INT;
import static java.lang.foreign.ValueLayout.JAVA_LONG;
import static java.nio.file.LinkOption.NOFOLLOW_LINKS;

/** Reads Darwin ACLs directly because the macOS JDK exposes only the POSIX mode. */
final class MacStateAcl {
    // Darwin sys/acl.h and sys/errno.h.
    private static final int ACL_TYPE_EXTENDED = 0x100;
    private static final int ACL_FIRST_ENTRY = 0;
    private static final int ACL_NEXT_ENTRY = -1;
    private static final int ACL_EXTENDED_ALLOW = 1;
    private static final int ACL_EXTENDED_DENY = 2;
    private static final int ENOENT = 2;
    private static final int EINVAL = 22;
    private static final long UUID_BYTES = 16;

    private MacStateAcl() {
    }

    static boolean ownerOnly(Path path) throws IOException {
        try (var arena = Arena.ofConfined()) {
            var state = arena.allocate(Native.CALL_STATE);
            var acl = (MemorySegment) Native.GET_ACL.invokeExact(state, arena.allocateFrom(path.toString()),
                    ACL_TYPE_EXTENDED);
            if (acl.equals(MemorySegment.NULL)) {
                if (errno(state) == ENOENT && Files.isDirectory(path, NOFOLLOW_LINKS)) {
                    return true;
                }
                throw new IOException("Cannot read the state directory ACL (errno " + errno(state) + ")");
            }
            try {
                return ownerOnly(acl, arena, state);
            } finally {
                int ignored = (int) Native.FREE.invokeExact(acl);
            }
        } catch (IOException failure) {
            throw failure;
        } catch (Throwable failure) {
            if (failure instanceof Error error && !(error instanceof LinkageError)) {
                throw error;
            }
            throw new IOException("Cannot verify the macOS state directory ACL", failure);
        }
    }

    private static boolean ownerOnly(MemorySegment acl, Arena arena, MemorySegment state) throws Throwable {
        var entryAddress = arena.allocate(ADDRESS);
        var tag = arena.allocate(JAVA_INT);
        MemorySegment owner = null;
        int position = ACL_FIRST_ENTRY;
        while ((int) Native.GET_ENTRY.invokeExact(state, acl, position, entryAddress) == 0) {
            var entry = entryAddress.get(ADDRESS, 0);
            if ((int) Native.GET_TAG.invokeExact(entry, tag) != 0) {
                throw new IOException("Cannot read the state directory ACL entry type");
            }
            switch (tag.get(JAVA_INT, 0)) {
                case ACL_EXTENDED_ALLOW -> {
                    if (owner == null) {
                        owner = arena.allocate(UUID_BYTES);
                        int uid = (int) Native.EFFECTIVE_UID.invokeExact();
                        if ((int) Native.UID_TO_UUID.invokeExact(uid, owner) != 0) {
                            throw new IOException("Cannot resolve the current user for the state directory ACL");
                        }
                    }
                    if (!ownedBy(entry, owner)) {
                        return false;
                    }
                }
                case ACL_EXTENDED_DENY -> {
                }
                default -> throw new IOException("Unsupported state directory ACL entry type");
            }
            position = ACL_NEXT_ENTRY;
        }
        // Darwin reports EINVAL at the end of a valid list.
        if (errno(state) != EINVAL) {
            throw new IOException("Cannot read the state directory ACL entries (errno " + errno(state) + ")");
        }
        return true;
    }

    private static boolean ownedBy(MemorySegment entry, MemorySegment owner) throws Throwable {
        var principal = (MemorySegment) Native.GET_QUALIFIER.invokeExact(entry);
        if (principal.equals(MemorySegment.NULL)) {
            throw new IOException("Cannot read the state directory ACL principal");
        }
        try {
            return (int) Native.COMPARE.invokeExact(principal, owner, UUID_BYTES) == 0;
        } finally {
            int ignored = (int) Native.FREE.invokeExact(principal);
        }
    }

    private static int errno(MemorySegment state) {
        return (int) Native.ERRNO.get(state, 0L);
    }

    private static final class Native {
        static final StructLayout CALL_STATE = Linker.Option.captureStateLayout();
        static final VarHandle ERRNO = CALL_STATE.varHandle(groupElement("errno"));
        private static final Linker LINKER = Linker.nativeLinker();
        private static final Linker.Option CAPTURE_ERRNO = Linker.Option.captureCallState("errno");
        static final MethodHandle GET_ACL = link("acl_get_link_np", FunctionDescriptor.of(ADDRESS, ADDRESS, JAVA_INT),
                CAPTURE_ERRNO);
        static final MethodHandle GET_ENTRY = link("acl_get_entry",
                FunctionDescriptor.of(JAVA_INT, ADDRESS, JAVA_INT, ADDRESS),
                CAPTURE_ERRNO);
        static final MethodHandle GET_TAG = link("acl_get_tag_type", FunctionDescriptor.of(JAVA_INT, ADDRESS, ADDRESS));
        static final MethodHandle GET_QUALIFIER = link("acl_get_qualifier", FunctionDescriptor.of(ADDRESS, ADDRESS));
        static final MethodHandle FREE = link("acl_free", FunctionDescriptor.of(JAVA_INT, ADDRESS));
        static final MethodHandle EFFECTIVE_UID = link("geteuid", FunctionDescriptor.of(JAVA_INT));
        static final MethodHandle UID_TO_UUID = link("mbr_uid_to_uuid",
                FunctionDescriptor.of(JAVA_INT, JAVA_INT, ADDRESS));
        static final MethodHandle COMPARE = link("memcmp",
                FunctionDescriptor.of(JAVA_INT, ADDRESS, ADDRESS, JAVA_LONG));

        private static MethodHandle link(String name, FunctionDescriptor descriptor, Linker.Option... options) {
            return LINKER.downcallHandle(LINKER.defaultLookup().find(name).orElseThrow(), descriptor, options);
        }
    }
}
