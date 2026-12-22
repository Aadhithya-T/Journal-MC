const { spawnSync } = require("child_process");
const fs = require("fs");
const path = require("path");

const rootDir = path.resolve(__dirname, "..");
const isWindows = process.platform === "win32";
const wrapperName = isWindows ? "gradlew.bat" : "gradlew";
const wrapperPath = path.join(rootDir, wrapperName);

const args = process.argv.slice(2);
const command = fs.existsSync(wrapperPath) ? wrapperPath : "gradle";

const result = spawnSync(command, args, {
    cwd: rootDir,
    stdio: "inherit",
    shell: isWindows
});

if (result.error) {
    console.error(`[run-gradle] Failed to execute ${command}: ${result.error.message}`);
    process.exit(1);
}

process.exit(result.status ?? 1);
