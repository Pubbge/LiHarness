#!/usr/bin/env node
/**
 * 一键打包桌面应用。
 *
 * macOS 默认只构建 .app（跳过 .dmg），再压缩成 zip：
 *   - hdiutil 在部分受限环境（CI、沙箱、没有图形会话的机器）里会失败；
 *   - 大多数人把 zip 解压到"应用程序"就能用，zip 也会保留 .app 的代码签名。
 *
 * 需要 .dmg 时显式执行：npm run package:installer
 *
 * Windows 产出两个文件，都放在仓库根目录的 dist/ 下：
 *   - LiHarness-<版本>-windows-x64-portable.zip：免安装版，解压后双击 LiHarness.exe 即可运行；
 *   - LiHarness_<版本>_x64-setup.exe：NSIS 安装程序（--installer 时还会构建 .msi）。
 *
 * 两个平台的产物都自带精简 JRE 和后端 jar（见 prepare-bundle.mjs），对方电脑不需要安装 Java。
 * jlink 生成的 JRE 只能在构建它的系统和 CPU 架构上运行，所以每个平台都要在对应的机器（或 CI）上打包。
 */

import { spawnSync } from "node:child_process";
import { cpSync, existsSync, mkdirSync, readdirSync, readFileSync, rmSync, statSync } from "node:fs";
import { dirname, join, resolve } from "node:path";
import { fileURLToPath } from "node:url";

const desktopDir = resolve(dirname(fileURLToPath(import.meta.url)), "..");
const repoRoot = resolve(desktopDir, "..");
const tauriConf = JSON.parse(readFileSync(join(desktopDir, "src-tauri", "tauri.conf.json"), "utf8"));
const version = tauriConf.version ?? "0.0.0";
const productName = tauriConf.productName ?? "LiHarness";
const wantsDmg = process.argv.includes("--dmg") || process.argv.includes("--installer");
const isMac = process.platform === "darwin";
const isWindows = process.platform === "win32";
const releaseDir = join(desktopDir, "src-tauri", "target", "release");
const distDir = join(repoRoot, "dist");

function run(command, args, options = {}) {
  console.log(`\n[bundle] $ ${command} ${args.join(" ")}`);
  const result = spawnSync(command, args, { stdio: "inherit", ...options });
  if (result.error) {
    console.error(`[bundle] 无法执行 ${command}：${result.error.message}`);
    process.exit(1);
  }
  if (result.status !== 0) {
    console.error(`[bundle] ${command} 退出码 ${result.status}`);
    process.exit(result.status ?? 1);
  }
}

// Tauri CLI 在 node_modules/.bin 里；npx 一定能找到它。
const npx = process.platform === "win32" ? "npx.cmd" : "npx";
const tauriArgs = ["tauri", "build"];
if (isMac && !wantsDmg) {
  // 只构建 .app；资源、签名、Info.plist 都由 Tauri 处理
  tauriArgs.push("--bundles", "app");
}
if (isWindows && !wantsDmg) {
  // 默认只要 NSIS 安装程序：.msi 需要 WiX，构建慢，一般用户也用不上
  tauriArgs.push("--bundles", "nsis");
}
run(npx, tauriArgs, { cwd: desktopDir, shell: process.platform === "win32" });

if (isMac) {
  const app = join(desktopDir, "src-tauri", "target", "release", "bundle", "macos", `${productName}.app`);
  if (!existsSync(app)) {
    console.error(`[bundle] 没有找到 ${app}`);
    process.exit(1);
  }

  const arch = process.arch === "arm64" ? "arm64" : "x64";
  const zip = join(distDir, `${productName}-${version}-macos-${arch}.zip`);
  mkdirSync(dirname(zip), { recursive: true });
  rmSync(zip, { force: true });

  // ditto 会保留 .app 里的符号链接、执行位、扩展属性和代码签名
  run("ditto", ["-c", "-k", "--keepParent", "--norsrc", "--noextattr", app, zip]);

  const sizeMb = (statSync(zip).size / 1024 / 1024).toFixed(1);
  console.log(`\n[bundle] 完成：${zip}（${sizeMb} MB）`);
  console.log(`[bundle] 也可以直接运行：${app}`);
}

if (isWindows) {
  const exe = join(releaseDir, `${productName}.exe`);
  const resources = join(desktopDir, "src-tauri", "resources");
  if (!existsSync(exe)) {
    console.error(`[bundle] 没有找到 ${exe}`);
    process.exit(1);
  }

  // 免安装版：exe 旁边放 resources/（自带 JRE 和后端 jar）。
  // 未安装的 Tauri 程序把 exe 所在目录当作资源目录，外壳会在 <exe 目录>/resources 下找到它们。
  const staging = join(distDir, productName);
  rmSync(staging, { recursive: true, force: true });
  mkdirSync(staging, { recursive: true });
  cpSync(exe, join(staging, `${productName}.exe`));
  cpSync(resources, join(staging, "resources"), {
    recursive: true,
    filter: (source) => !source.endsWith(".gitkeep"),
  });

  const zip = join(distDir, `${productName}-${version}-windows-x64-portable.zip`);
  rmSync(zip, { force: true });
  // 用系统自带的 bsdtar（Windows 10 1803 起都有）打 zip；PATH 里可能先找到 Git 的 GNU tar，它不会写 zip，所以写全路径
  const tar = join(process.env.SystemRoot ?? "C:\\Windows", "System32", "tar.exe");
  run(tar, ["-a", "-c", "-f", zip, "-C", distDir, productName]);
  rmSync(staging, { recursive: true, force: true });

  // 安装程序一并复制到 dist/，方便上传
  const nsisDir = join(releaseDir, "bundle", "nsis");
  const installers = existsSync(nsisDir) ? readdirSync(nsisDir).filter((f) => f.endsWith(".exe")) : [];
  for (const installer of installers) {
    cpSync(join(nsisDir, installer), join(distDir, installer));
  }

  const sizeMb = (statSync(zip).size / 1024 / 1024).toFixed(1);
  console.log(`\n[bundle] 完成：${zip}（${sizeMb} MB）`);
  console.log("[bundle] 解压后双击 LiHarness.exe 即可运行，不需要安装 Java。");
  installers.forEach((installer) => console.log(`[bundle] 安装程序：${join(distDir, installer)}`));
}
