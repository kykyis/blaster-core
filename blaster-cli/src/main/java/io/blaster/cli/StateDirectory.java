package io.blaster.cli;

import java.io.IOException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.FileStore;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.AclEntry;
import java.nio.file.attribute.AclEntryFlag;
import java.nio.file.attribute.AclEntryPermission;
import java.nio.file.attribute.AclEntryType;
import java.nio.file.attribute.AclFileAttributeView;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.FileAttribute;
import java.nio.file.attribute.PosixFileAttributeView;
import java.nio.file.attribute.PosixFilePermission;
import java.nio.file.attribute.PosixFilePermissions;
import java.nio.file.attribute.UserPrincipal;
import java.util.EnumSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.TimeUnit;

import static java.nio.file.LinkOption.NOFOLLOW_LINKS;

final class StateDirectory {
    private static final Set<String> POSIX_LOCAL = Set.of("apfs", "hfs", "hfsplus", "ext2", "ext3", "ext4",
            "xfs", "btrfs", "zfs", "tmpfs", "ramfs", "overlay", "ufs");
    private static final Set<String> WINDOWS_LOCAL = Set.of("ntfs", "refs");
    private static final boolean MACOS = System.getProperty("os.name").startsWith("Mac");
    private static final boolean WINDOWS = System.getProperty("os.name").startsWith("Windows");

    private StateDirectory() {
    }

    static Path open(Path requested, boolean create) throws IOException {
        var path = requested.toAbsolutePath().normalize();
        if (path.getParent() == null) {
            throw new IOException("Use a private state subdirectory");
        }

        try {
            var parent = path.getParent().toRealPath();
            path = parent.resolve(path.getFileName());
            if (!create && Files.notExists(path, NOFOLLOW_LINKS)) {
                return path;
            }

            var store = localStore(parent);

            var owner = path.getFileSystem().getUserPrincipalLookupService()
                    .lookupPrincipalByName(System.getProperty("user.name"));
            var permissions = PosixFilePermissions.fromString("rwx------");
            var acl = AclEntry.newBuilder().setType(AclEntryType.ALLOW).setPrincipal(owner)
                    .setPermissions(EnumSet.allOf(AclEntryPermission.class))
                    .setFlags(AclEntryFlag.FILE_INHERIT, AclEntryFlag.DIRECTORY_INHERIT).build();

            if (create) {
                createDirectory(path, owner, permissions, acl);
            }

            verifyPrivateDirectory(path, store, owner, permissions);

            return path;
        } catch (UnsupportedOperationException | SecurityException unsupported) {
            throw new IOException("Cannot verify state directory ownership and access", unsupported);
        }
    }

    private static FileStore localStore(Path parent) throws IOException {
        var store = Files.getFileStore(parent);
        var fsType = store.type().toLowerCase(Locale.ROOT);
        if (!(WINDOWS ? WINDOWS_LOCAL : POSIX_LOCAL).contains(fsType)) {
            throw new IOException("Unsupported state filesystem: " + fsType);
        }
        if (WINDOWS) {
            requireLocalDrive(parent);
        }

        return store;
    }

    private static void createDirectory(Path path, UserPrincipal owner, Set<PosixFilePermission> permissions,
            AclEntry acl) throws IOException {
        boolean created = false;
        try {
            Files.createDirectory(path,
                    WINDOWS ? initialAcl(acl) : PosixFilePermissions.asFileAttribute(permissions));
            created = true;
        } catch (FileAlreadyExistsException existing) {
            // Existing state directories must already have private permissions.
        }

        if (created && WINDOWS) {
            secureWindowsDirectory(path, owner);
        }
    }

    private static void verifyPrivateDirectory(Path path, FileStore store, UserPrincipal owner,
            Set<PosixFilePermission> permissions) throws IOException {
        var initial = Files.readAttributes(path, BasicFileAttributes.class, NOFOLLOW_LINKS);
        if (!initial.isDirectory() || !Files.getFileStore(path).equals(store)) {
            throw new IOException("State path must be a directory on the same local filesystem as its parent");
        }

        var view = WINDOWS
                ? Files.getFileAttributeView(path, AclFileAttributeView.class, NOFOLLOW_LINKS)
                : Files.getFileAttributeView(path, PosixFileAttributeView.class, NOFOLLOW_LINKS);
        if (view == null || !owner.equals(view.getOwner())) {
            throw new IOException("State directory must be owned by the current user");
        }
        boolean privateAccess = view instanceof AclFileAttributeView aclView
                ? ownerOnly(aclView.getAcl(), owner)
                : ((PosixFileAttributeView) view).readAttributes().permissions().equals(permissions);
        if (!privateAccess) {
            throw new IOException("State directory must be private to the current user");
        }

        if (MACOS) {
            if (!MacStateAcl.ownerOnly(path)) {
                throw new IOException("State directory ACL must grant access only to the current user");
            }
            var checked = Files.readAttributes(path, BasicFileAttributes.class, NOFOLLOW_LINKS);
            if (!checked.isDirectory() || !Objects.equals(initial.fileKey(), checked.fileKey())) {
                throw new IOException("State directory changed during ACL verification");
            }
        }
    }

    private static void secureWindowsDirectory(Path path, UserPrincipal owner) throws IOException {
        var view = windowsAcl(path);
        if (!view.getOwner().equals(owner)) {
            view.setOwner(owner);
        }

        if (!ownerOnly(view.getAcl(), owner)) {
            verifyWindowsCommand("Cannot make the state directory private",
                    windowsTool("icacls.exe").toString(), path.toString(), "/inheritance:r", "/L", "/Q");
        }
    }

    static AclFileAttributeView windowsAcl(Path path) throws IOException {
        var view = Files.getFileAttributeView(path, AclFileAttributeView.class, NOFOLLOW_LINKS);
        if (view == null) {
            throw new IOException("Cannot verify state directory ACL");
        }
        return view;
    }

    private static boolean ownerOnly(List<AclEntry> acl, UserPrincipal owner) {
        return acl.stream().noneMatch(entry -> entry.type() == AclEntryType.ALLOW
                && !entry.principal().equals(owner) && !entry.permissions().isEmpty());
    }

    private static FileAttribute<List<AclEntry>> initialAcl(AclEntry acl) {
        return new FileAttribute<>() {
            public String name() {
                return "acl:acl";
            }

            public List<AclEntry> value() {
                return List.of(acl);
            }
        };
    }

    private static void requireLocalDrive(Path directory) throws IOException {
        var root = directory.getRoot().toString();
        if (root.length() != 3 || !root.substring(0, 1).matches("[A-Za-z]") || root.charAt(1) != ':') {
            throw new IOException("State directory must be on a local Windows drive");
        }
        var powershell = windowsTool("WindowsPowerShell", "v1.0", "powershell.exe");
        var command = "$drive = [System.IO.DriveInfo]::new('" + root.substring(0, 1)
                + "'); if ($drive.DriveType -in @('Fixed', 'Removable', 'Ram')) { exit 0 }; exit 1";
        verifyWindowsCommand("State directory must be on a verified local Windows drive",
                powershell.toString(), "-NoLogo", "-NoProfile", "-NonInteractive", "-Command", command);
    }

    private static Path windowsTool(String... path) throws IOException {
        var systemRoot = System.getenv("SystemRoot");
        if (systemRoot == null) {
            throw new IOException("Cannot locate the Windows system tools");
        }
        return Path.of(systemRoot, "System32")
                .resolve(Path.of(path[0], java.util.Arrays.copyOfRange(path, 1, path.length)));
    }

    private static void verifyWindowsCommand(String message, String... command) throws IOException {
        var check = new ProcessBuilder(command)
                .redirectOutput(ProcessBuilder.Redirect.DISCARD).redirectError(ProcessBuilder.Redirect.DISCARD).start();
        try {
            if (!check.waitFor(5, TimeUnit.SECONDS) || check.exitValue() != 0) {
                throw new IOException(message);
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IOException(message, interrupted);
        } finally {
            if (check.isAlive()) {
                check.destroyForcibly();
            }
        }
    }
}
