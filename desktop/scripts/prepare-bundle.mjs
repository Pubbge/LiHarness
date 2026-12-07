#!/usr/bin/env node
/**
 * 为 Tauri 安装包准备"自带运行时"：
 *
 * 1. 用 Maven 构建后端可执行 jar（backend/liharness-server/target/liharness-server.jar）；
 * 2. 用 jlink 从本机 JDK 生成一个精简 JRE（desktop/src-tauri/resources/runtime）；
 * 3. 把 jar 复制到 desktop/src-tauri/resources/liharness-server.jar。
 *
 * Tauri 会把这个 resources 目录原样放进安装包，Rust 外壳启动时优先使用其中的
 * runtime/bin/java 和 liharness-server.jar，因此用户机器上不需要安装 Java。
 *
 * 用法（在 desktop 目录）：npm run prepare:bundle
 * 也可以直接：node scripts/prepare-bundle.mjs
 */

import { execFileSync, spawnSync } from "node:child_process";
import {
  chmodSync,
  copyFileSync,
  existsSync,
  mkdirSync,
  readdirSync,
  realpathSync,
  rmSync,
  statSync,
} from "node:fs";
import { dirname, join, resolve } from "node:path";
import { fileURLToPath } from "node:url";

const scriptDir = dirname(fileURLToPath(import.meta.url));
const desktopDir = resolve(scriptDir, "..");
const repoRoot = resolve(desktopDir, "..");
const tauriDir = join(desktopDir, "src-tauri");
const resourcesDir = join(tauriDir, "resources");
const runtimeDir = join(resourcesDir, "runtime");
const jarSource = join(repoRoot, "backend", "liharness-server", "target", "liharness-server.jar");
const jarTarget = join(resourcesDir, "liharness-server.jar");

/**
 * 后端用到的 JDK 模块。前半部分来自 jdeps 对后端 jar 的分析，
 * 后半部分是 TLS、字符集、时区/本地化数据和 Spring Boot 嵌套 jar 所需的补充模块。
 *
 * 如果以后新增了依赖（例如 JDBC 驱动、JNDI、脚本引擎），记得把对应模块加进来，
 * 否则打包后的应用会在运行时才报 NoClassDefFoundError / 找不到 Provider。
 */
const MODULES = [
  "java.base",
  "java.compiler",
  "java.desktop",
  "java.instrument",
  "java.logging",
  "java.management",
  "java.naming",
  "java.net.http",
  "java.prefs",
  "java.rmi",
  "java.scripting",
  "java.security.jgss",
  "java.sql",
  "java.xml",
  "jdk.crypto.ec",
  "jdk.jfr",
  "jdk.unsupported",
  "jdk.zipfs",
  "jdk.charsets",
  "jdk.localedata",
];

function log(message) {
  console.log(`[bundle] ${message}`);
}

function fail(message) {
  console.error(`\n[bundle] 失败：${message}\n`);
  process.exit(1);
}

function run(command, args, options = {}) {
  log(`$ ${command} ${args.join(" ")}`);
  const result = spawnSync(command, args, { stdio: "inherit", ...options });
  if (result.error) {
    throw new Error(`无法执行 ${command}：${result.error.message}`);
  }
  if (result.status !== 0) {
    throw new Error(`${command} 退出码 ${result.status}`);
  }
}

function hasFile(path) {
  try {
    return statSync(path).isFile();
  } catch {
    return false;
  }
}

/** 判断一个目录是不是完整的 JDK（必须同时有 java、javac、jlink） */
function isJavaHome(home) {
  if (!home) return false;
  const exe = process.platform === "win32" ? ".exe" : "";
  return (
    hasFile(join(home, "bin", `java${exe}`)) &&
    hasFile(join(home, "bin", `javac${exe}`)) &&
    hasFile(join(home, "bin", `jlink${exe}`))
  );
}

/** 读取 `java -version` 的大版本号（17、21……） */
function javaMajorVersion(javaHome) {
  const exe = process.platform === "win32" ? "java.exe" : "java";
  const java = join(javaHome, "bin", exe);
  const result = spawnSync(java, ["-version"], { encoding: "utf8" });
  const text = `${result.stderr ?? ""}${result.stdout ?? ""}`;
  const match = text.match(/version "(\d+)(?:\.(\d+))?/);
  if (!match) fail(`无法识别 Java 版本：\n${text}`);
  return Number(match[1]);
}

/** 从 `java` 可执行文件反推 JDK 根目录 */
function javaHomeFromBinary(binary) {
  if (!binary) return null;
  try {
    return dirname(dirname(realpathSync(binary)));
  } catch {
    return null;
  }
}

/**
 * 找到本机 JDK：优先 JAVA_HOME，其次系统默认 java，macOS 上再问 java_home。
 * 注意必须找到 jlink，因此 JRE 不算。
 */
function findJavaHome() {
  const candidates = [];
  if (process.env.JAVA_HOME) candidates.push(process.env.JAVA_HOME);

  if (process.platform === "darwin") {
    try {
      const home = execFileSync("/usr/libexec/java_home", ["-v", "17"], {
        encoding: "utf8",
      }).trim();
      if (home) candidates.push(home);
    } catch {
      // 没有装 17 就继续用默认 java 探测
    }
  }

  if (process.platform === "win32") {
    try {
      const out = execFileSync("where", ["java"], { encoding: "utf8" }).trim();
      candidates.push(javaHomeFromBinary(out.split(/\r?\n/)[0]));
    } catch {
      // 忽略
    }
  } else {
    try {
      const out = execFileSync("which", ["java"], { encoding: "utf8" }).trim();
      candidates.push(javaHomeFromBinary(out));
    } catch {
      // 忽略
    }
  }

  for (const home of candidates) {
    if (isJavaHome(home)) return home;
  }

  fail(
    "找不到带 jlink 的 JDK 17 或更高版本。\n" +
      "  macOS：brew install --cask temurin@17，或设置 JAVA_HOME 指向 JDK 17。\n" +
      "  Windows：winget install EclipseAdoptium.Temurin.17.JDK。\n" +
      "  Linux：apt install openjdk-17-jdk。\n" +
      "  当前 JAVA_HOME = " +
      (process.env.JAVA_HOME || "(未设置)"),
  );
}

/** 构建后端 jar。Maven wrapper 会继承同一个 JAVA_HOME，避免用到别的 JDK。 */
function buildBackend(javaHome) {
  const env = { ...process.env, JAVA_HOME: javaHome };
  const args = ["-q", "package", "-DskipTests"];
  const mvnw = join(repoRoot, process.platform === "win32" ? "mvnw.cmd" : "mvnw");

  if (hasFile(mvnw)) {
    log("构建后端 jar（./mvnw package -DskipTests）…");
    if (process.platform === "win32") {
      run("cmd.exe", ["/d", "/s", "/c", "mvnw.cmd", ...args], { cwd: repoRoot, env });
    } else {
      try {
        chmodSync(mvnw, 0o755);
      } catch {
        // 只读文件系统上失败也没关系，后面执行会给出更明确的错误
      }
      run(mvnw, args, { cwd: repoRoot, env });
    }
  } else {
    // 有些 checkout 里 mvnw 被 .gitignore 排除；如果本机装了 Maven，就用系统 mvn。
    log("找不到 Maven wrapper，尝试使用系统 mvn 构建后端 jar…");
    if (process.platform === "win32") {
      run("cmd.exe", ["/d", "/s", "/c", "mvn", ...args], { cwd: repoRoot, env });
    } else {
      run("mvn", args, { cwd: repoRoot, env });
    }
  }

  if (!hasFile(jarSource)) {
    fail(`Maven 构建结束，但没有找到 ${jarSource}`);
  }
}

/**
 * 递归修正 jlink 运行时的文件权限：
 *
 * - 给 `bin/`、`jspawnhelper`、`.dylib`、`.so` 补上执行位；
 * - 给所有文件补上用户写权限。jlink 会把 legal/ 下的许可证文件生成成 444，
 *   Tauri 的构建脚本下一次用 fs::copy 覆盖它们时会报 "Permission denied"。
 */
function ensureRuntimePermissions(root) {
  if (process.platform === "win32") return;

  const visit = (dir) => {
    for (const entry of readdirSync(dir, { withFileTypes: true })) {
      const path = join(dir, entry.name);
      if (entry.isDirectory()) {
        visit(path);
        continue;
      }
      if (!entry.isFile()) continue;

      const relative = path.slice(root.length + 1);
      const shouldBeExecutable =
        relative.startsWith("bin/") ||
        entry.name === "jspawnhelper" ||
        entry.name.endsWith(".dylib") ||
        entry.name.endsWith(".so");

      try {
        const mode = statSync(path).mode & 0o777;
        let next = mode | 0o200; // 保证下一次构建能覆盖
        if (shouldBeExecutable) next |= 0o111;
        if (next !== mode) chmodSync(path, next);
      } catch {
        // 忽略：有些文件系统不支持 chmod
      }
    }
  };

  visit(root);
  // bin/java 是最关键的，单独再设一次
  try {
    chmodSync(join(root, "bin", "java"), 0o755);
  } catch {
    // 忽略
  }
}

function directorySize(dir) {
  let total = 0;
  for (const entry of readdirSync(dir, { withFileTypes: true })) {
    const path = join(dir, entry.name);
    if (entry.isDirectory()) total += directorySize(path);
    else if (entry.isFile()) total += statSync(path).size;
  }
  return total;
}

function buildRuntime(javaHome, major) {
  const jlink = join(javaHome, "bin", process.platform === "win32" ? "jlink.exe" : "jlink");

  log(`生成精简 JRE（${MODULES.length} 个模块）…`);
  rmSync(runtimeDir, { recursive: true, force: true });
  mkdirSync(resourcesDir, { recursive: true });

  // JDK 21 起推荐 zip-N；JDK 17 只认识 0/1/2。
  const compression = major >= 21 ? "--compress=zip-6" : "--compress=2";
  const baseArgs = [
    "--add-modules",
    MODULES.join(","),
    "--strip-debug",
    "--no-man-pages",
    "--no-header-files",
    "--output",
    runtimeDir,
  ];

  try {
    run(jlink, [...baseArgs, compression]);
  } catch {
    // 压缩参数不兼容时退回不压缩：体积大一点，但一定能生成。
    log("带压缩的 jlink 失败，改为不压缩重试…");
    rmSync(runtimeDir, { recursive: true, force: true });
    run(jlink, baseArgs);
  }

  ensureRuntimePermissions(runtimeDir);
}

function main() {
  log(`仓库根目录：${repoRoot}`);
  const javaHome = findJavaHome();
  const major = javaMajorVersion(javaHome);
  if (major < 17) {
    fail(`需要 JDK 17 或更高版本，当前是 ${major}（${javaHome}）`);
  }
  log(`使用 JDK ${major}：${javaHome}`);

  buildBackend(javaHome);
  buildRuntime(javaHome, major);

  log("复制后端 jar…");
  copyFileSync(jarSource, jarTarget);

  const runtimeMb = (directorySize(runtimeDir) / 1024 / 1024).toFixed(1);
  const jarMb = (statSync(jarTarget).size / 1024 / 1024).toFixed(1);
  log(`完成：JRE ${runtimeMb} MB，jar ${jarMb} MB`);
  log(`资源目录：${resourcesDir}`);
  log("下一步：npm run tauri build（或直接 npm run package）");
}

try {
  main();
} catch (error) {
  fail(error instanceof Error ? error.message : String(error));
}
