"""
Compile the Java code and assemble the mod as players receive it.

The Java code is compiled against stubs of the game classes from java/stubs, because
the game jar is closed and not available in CI. The compiled jar is the Java agent the
game is launched with. It is written inside the working tree, so the working tree
itself can serve as the mod folder in the game. Stubs exist only for compilation, so
the jar may hold only the mod package and the build stops on anything else.

By default the mod goes to build/CleanFrameInPZ together with a zip archive whose root
is the mod folder, ready to unpack into the game's mods folder. With --workshop it goes
to build/Contents/mods/CleanFrameInPZ instead, the layout a Steam Workshop upload
expects, and no archive is made. Either way mod.info carries the release version.

Every file is either shipped or skipped by its extension. A file of any other kind
stops the build, so it can neither leak to players nor be dropped without notice.
"""

import argparse
import hashlib
import re
import shutil
import subprocess
import urllib.request
import zipfile
from dataclasses import dataclass
from pathlib import Path

REPOSITORY_ROOT: Path = Path(__file__).resolve().parents[2]
BUILD_FOLDER: Path = REPOSITORY_ROOT / "build"
# Downloads survive between builds, so a local build does not fetch them every time.
DEPENDENCIES_FOLDER: Path = BUILD_FOLDER / "dependencies"
CLASSES_FOLDER: Path = BUILD_FOLDER / "classes"
STUBS_SOURCE_FOLDER: Path = REPOSITORY_ROOT / "java" / "stubs"
MOD_SOURCE_FOLDER: Path = REPOSITORY_ROOT / "java" / "src"
LICENSE_PATH: Path = REPOSITORY_ROOT / "LICENSE"
MOD_ID: str = "CleanFrameInPZ"
MOD_PACKAGE_FOLDER: str = "com/phoresl/cleanframe"
# Players point -javaagent: at this path inside the mod folder.
JAR_PATH: Path = REPOSITORY_ROOT / "42" / "media" / "java" / "client" / f"{MOD_ID}.jar"
# Must match the Java version of the runtime bundled with the game.
JAVA_RELEASE: str = "25"
# Must match the agent class in java/src.
AGENT_CLASS: str = "com.phoresl.cleanframe.Agent"

SHIPPED_EXTENSIONS: set[str] = {".info", ".jar", ".png"}
# .keep holds empty folders.
SKIPPED_EXTENSIONS: set[str] = {".keep"}
MOD_VERSION_PATTERN: re.Pattern[str] = re.compile(
    r"^modversion=[^\r\n]*$", re.MULTILINE
)
# Must match tag_pattern in cliff.toml.
RELEASE_VERSION_PATTERN: re.Pattern[str] = re.compile(r"[0-9]+\.[0-9]+\.[0-9]+")


@dataclass(frozen=True)
class Dependency:
    """
    A jar the Java code is compiled against, pinned by its SHA-256 checksum.
    """

    file_name: str
    url: str
    sha256: str


# LWJGL must match the version bundled in the game jar.
DEPENDENCIES: list[Dependency] = [
    Dependency(
        file_name="lwjgl-3.4.1.jar",
        url="https://repo1.maven.org/maven2/org/lwjgl/lwjgl/3.4.1/lwjgl-3.4.1.jar",
        sha256="9b1c3a3a078c2377219ecb8a2662730b3dece07c10592cf1d12f957286037b69",
    ),
    Dependency(
        file_name="lwjgl-opengl-3.4.1.jar",
        url="https://repo1.maven.org/maven2/org/lwjgl/lwjgl-opengl/3.4.1/lwjgl-opengl-3.4.1.jar",
        sha256="a76b8fd9ff7428ae5e0f01b8f91a4e44debba87285048e965757742093418702",
    ),
]


def calculate_sha256(path: Path) -> str:
    """
    Return the SHA-256 checksum of a file as a hexadecimal string.
    """
    return hashlib.sha256(path.read_bytes()).hexdigest()


def download_dependency(dependency: Dependency) -> Path:
    """
    Return the path of a dependency, downloading it when it is missing or damaged.
    """
    path: Path = DEPENDENCIES_FOLDER / dependency.file_name
    if path.is_file() and calculate_sha256(path) == dependency.sha256:
        return path
    DEPENDENCIES_FOLDER.mkdir(parents=True, exist_ok=True)
    with urllib.request.urlopen(dependency.url) as response:
        path.write_bytes(response.read())
    actual_sha256: str = calculate_sha256(path)
    if actual_sha256 != dependency.sha256:
        path.unlink()
        message: str = (
            f"{dependency.url} has the checksum {actual_sha256}, "
            f"expected {dependency.sha256}."
        )
        raise ValueError(message)
    return path


def find_tool(name: str) -> str:
    """
    Return the full path of a JDK tool on the PATH.
    """
    path: str | None = shutil.which(name)
    if path is None:
        message: str = f"{name} is not on the PATH, the build needs JDK {JAVA_RELEASE}."
        raise FileNotFoundError(message)
    return path


def compile_sources(
    source_folder: Path, output_folder: Path, class_path: list[Path]
) -> None:
    """
    Compile every Java file of a folder, treating each compiler warning as an error.
    """
    source_files: list[str] = sorted(
        str(path) for path in source_folder.rglob("*.java")
    )
    if not source_files:
        message: str = (
            f"{source_folder.relative_to(REPOSITORY_ROOT)} has no Java files."
        )
        raise ValueError(message)
    command: list[str] = [
        find_tool("javac"),
        "--release",
        JAVA_RELEASE,
        "-Xlint:all",
        "-Werror",
        "-d",
        str(output_folder),
    ]
    if class_path:
        command += ["--class-path", ":".join(str(path) for path in class_path)]
    # The command consists of the compiler and paths from the repository only.
    subprocess.run([*command, *source_files], check=True)  # noqa: S603


def write_jar(classes_folder: Path) -> None:
    """
    Pack the compiled mod classes, the agent manifest and the license into the jar.

    The jar may hold only the mod package, so a stray class stops the build, and
    it must hold the agent class that the manifest names.
    """
    class_files: list[Path] = sorted(
        path for path in classes_folder.rglob("*") if path.is_file()
    )
    for class_file in class_files:
        entry_name: str = class_file.relative_to(classes_folder).as_posix()
        if not entry_name.startswith(f"{MOD_PACKAGE_FOLDER}/"):
            message: str = (
                f"{entry_name} is outside {MOD_PACKAGE_FOLDER}, "
                "so it must not go into the mod jar."
            )
            raise ValueError(message)
    agent_class_file: Path = classes_folder / f"{AGENT_CLASS.replace('.', '/')}.class"
    if not agent_class_file.is_file():
        message = (
            f"{AGENT_CLASS} is not compiled, so the jar would not start as an agent."
        )
        raise ValueError(message)
    JAR_PATH.parent.mkdir(parents=True, exist_ok=True)
    with zipfile.ZipFile(JAR_PATH, "w", compression=zipfile.ZIP_DEFLATED) as jar:
        jar.writestr(
            "META-INF/MANIFEST.MF",
            f"Manifest-Version: 1.0\nPremain-Class: {AGENT_CLASS}\n",
        )
        jar.write(LICENSE_PATH, "META-INF/LICENSE")
        for class_file in class_files:
            jar.write(class_file, class_file.relative_to(classes_folder).as_posix())


def build_jar() -> None:
    """
    Compile the stubs and the mod and pack the mod classes into its jar.
    """
    dependency_paths: list[Path] = [
        download_dependency(dependency) for dependency in DEPENDENCIES
    ]
    stubs_classes_folder: Path = CLASSES_FOLDER / "stubs"
    mod_classes_folder: Path = CLASSES_FOLDER / "mod"
    compile_sources(STUBS_SOURCE_FOLDER, stubs_classes_folder, [])
    compile_sources(
        MOD_SOURCE_FOLDER, mod_classes_folder, [stubs_classes_folder, *dependency_paths]
    )
    write_jar(mod_classes_folder)


def find_version_folders() -> list[Path]:
    """
    Return the folders of the game versions the mod supports, such as 42.
    """
    version_folders: list[Path] = sorted(
        path
        for path in REPOSITORY_ROOT.iterdir()
        if path.is_dir() and path.name[0].isdigit()
    )
    if not version_folders:
        message: str = "The repository has no version folder such as 42."
        raise ValueError(message)
    return version_folders


def is_shipped(source_file: Path) -> bool:
    """
    Tell whether a file goes to players.

    A file whose kind the build does not know is rejected.
    """
    # Path.suffix is empty for a dot file such as .keep, so its name is the extension.
    extension: str = source_file.suffix.lower() or source_file.name.lower()
    if extension in SHIPPED_EXTENSIONS:
        return True
    if extension in SKIPPED_EXTENSIONS:
        return False
    message: str = (
        f"{source_file.relative_to(REPOSITORY_ROOT)} is neither shipped nor skipped, "
        "add its extension to the build."
    )
    raise ValueError(message)


def write_mod_version(mod_info: Path, version: str) -> None:
    """
    Replace the modversion line of a copied mod.info with the release version.
    """
    content: str = mod_info.read_text(encoding="utf-8")
    new_content, replacements = MOD_VERSION_PATTERN.subn(
        f"modversion={version}", content
    )
    if replacements != 1:
        message: str = (
            f"{mod_info} must have exactly one modversion line, it has {replacements}."
        )
        raise ValueError(message)
    mod_info.write_text(new_content, encoding="utf-8")


def assemble(mod_folder: Path, version: str) -> None:
    """
    Copy the shipped files and the license into the mod folder, set the mod version.
    """
    version_folders: list[Path] = find_version_folders()
    mod_folder.mkdir(parents=True)
    shutil.copy2(LICENSE_PATH, mod_folder / LICENSE_PATH.name)
    for source_folder in [REPOSITORY_ROOT / "common", *version_folders]:
        target_folder: Path = mod_folder / source_folder.name
        # Every source folder is created, so an empty one is shipped as well.
        target_folder.mkdir(parents=True)
        for source_file in sorted(
            path for path in source_folder.rglob("*") if path.is_file()
        ):
            if not is_shipped(source_file):
                continue
            target_file: Path = target_folder / source_file.relative_to(source_folder)
            target_file.parent.mkdir(parents=True, exist_ok=True)
            shutil.copy2(source_file, target_file)
            if target_file.name == "mod.info":
                write_mod_version(target_file, version)
    # The game lists a mod only if common or the running version folder has mod.info.
    for version_folder in version_folders:
        if (
            not (mod_folder / "common" / "mod.info").is_file()
            and not (mod_folder / version_folder.name / "mod.info").is_file()
        ):
            message: str = (
                f"Neither common nor {version_folder.name} has mod.info, "
                "so the game would not list the mod."
            )
            raise ValueError(message)


def make_archive(mod_folder: Path, version: str) -> Path:
    """
    Pack the mod folder into a zip archive, keeping empty folders.
    """
    archive_path: Path = BUILD_FOLDER / f"{MOD_ID}-{version}.zip"
    with zipfile.ZipFile(
        archive_path, "w", compression=zipfile.ZIP_DEFLATED
    ) as archive:
        # zipfile stores only what it is given, so every folder gets its own entry.
        for path in sorted([mod_folder, *mod_folder.rglob("*")]):
            archive.write(path, path.relative_to(mod_folder.parent).as_posix())
    return archive_path


def clean_build_folder() -> None:
    """
    Remove the results of the previous build, keeping the downloaded dependencies.
    """
    if not BUILD_FOLDER.exists():
        return
    for path in BUILD_FOLDER.iterdir():
        if path == DEPENDENCIES_FOLDER:
            continue
        if path.is_dir():
            shutil.rmtree(path)
        else:
            path.unlink()


def main() -> None:
    """
    Build the jar and the mod in the layout chosen on the command line.
    """
    parser: argparse.ArgumentParser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument(
        "version", help="The release version written into mod.info, such as 1.0.0."
    )
    parser.add_argument(
        "--workshop",
        action="store_true",
        help="Build the Steam Workshop layout without an archive.",
    )
    arguments: argparse.Namespace = parser.parse_args()

    if RELEASE_VERSION_PATTERN.fullmatch(arguments.version) is None:
        message: str = f"{arguments.version} is not a release version such as 1.0.0."
        raise ValueError(message)
    clean_build_folder()
    build_jar()
    print(f"Built {JAR_PATH.relative_to(REPOSITORY_ROOT)}.")
    if arguments.workshop:
        mod_folder: Path = BUILD_FOLDER / "Contents" / "mods" / MOD_ID
    else:
        mod_folder = BUILD_FOLDER / MOD_ID
    assemble(mod_folder, arguments.version)
    print(f"Assembled the mod in {mod_folder.relative_to(REPOSITORY_ROOT)}.")
    if not arguments.workshop:
        archive_path: Path = make_archive(mod_folder, arguments.version)
        print(f"Packed the mod into {archive_path.relative_to(REPOSITORY_ROOT)}.")


if __name__ == "__main__":
    main()
