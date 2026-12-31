import sbt.*
import scala.scalanative.build.NativeConfig
import scala.sys.process.Process

object WindowsNative:
  // Windows ARM64 GC and stack unwinding support arrived in Scala Native 0.5.13.
  // Use the Windows x64 ABI on both hosts while the build targets 0.5.12.
  private val triple = "x86_64-pc-windows-msvc"

  def configure(config: NativeConfig, root: File): NativeConfig =
    val source = root / "project" / "windows" / "pthread_self.c"
    val dir = root / "target" / "windows" / Hash.toHex(Hash(source))
    val obj = dir / "pthread_self.obj"
    val lib = dir / "pthread.lib"
    if !lib.exists then
      IO.createDirectory(dir)
      val archive = config.clang.resolveSibling("llvm-lib.exe")
      val compile =
        Seq(config.clang.toString, "-target", triple, "-c", source.getPath, "-o", obj.getPath)
      if Process(compile).! != 0 then sys.error("Could not compile the Kyo thread ID adapter")
      if Process(Seq(archive.toString, s"/out:$lib", obj.getPath)).! != 0 then
        sys.error("Could not archive the Kyo thread ID adapter")
    config.withTargetTriple(triple).withLinkingOptions(_ :+ s"-L$dir")
end WindowsNative
