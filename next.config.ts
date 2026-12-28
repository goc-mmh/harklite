import type { NextConfig } from "next";

const nextConfig: NextConfig = {
  reactStrictMode: true,
  // Desktop (.exe) build ke liye self-contained server
  output: "standalone",
};

export default nextConfig;
