import java.nio.file.{Files, Path}
import sbt.*
import sbt.Keys.incOptions
import scala.jdk.CollectionConverters.*
import scala.scalanative.sbtplugin.ScalaNativePlugin
import scala.util.Using
import xsbti.compile.AuxiliaryClassFiles

/** Delete the `.nir` files of a class together with the class.
  *
  * The incremental compiler deletes the files of a class whose source is gone or changed. It knows
  * `.class` and `.tasty`, and the Scala.js plugin tells it about `.sjsir`. The Scala Native plugin
  * 0.5.12 does not tell it about `.nir`, so the linker still finds a class that moved to another
  * module, and fails on the types that only the old module could see.
  */
object NirFiles extends AutoPlugin:
  override def requires = ScalaNativePlugin
  override def trigger = allRequirements

  private object Nir extends AuxiliaryClassFiles:
    // A lambda and a helper of the reflection have a `.nir` file and no class file of their own. Their
    // names start with the name of the class that holds them.
    override def associatedFiles(classFile: Path): Array[Path] =
      val name = classFile.getFileName.toString
      val dir = classFile.getParent
      if !name.endsWith(".class") || !Files.isDirectory(dir) then Array.empty
      else
        val owner = name.stripSuffix(".class")
        def owned(nir: String) = nir == s"$owner.nir" ||
          nir.startsWith(owner + "$$Lambda$") || nir.startsWith(owner + "$scalanative$")
        Using.resource(Files.newDirectoryStream(dir, "*.nir"))(
          _.asScala.filter(file => owned(file.getFileName.toString)).toArray
        )

  private val options =
    incOptions ~= (old => old.withAuxiliaryClassFiles(old.auxiliaryClassFiles :+ Nir))

  override def projectSettings: Seq[Setting[?]] =
    inConfig(Compile)(options) ++ inConfig(Test)(options)
end NirFiles
