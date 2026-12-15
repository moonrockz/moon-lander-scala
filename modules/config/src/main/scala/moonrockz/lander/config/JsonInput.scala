package moonrockz.lander.config

import upickle.core.{ArrVisitor, ObjVisitor}

// Parse numeric tokens before ujson can convert them to lossy doubles.
// None represents a JSON null member, which contributes nothing to an overlay.
private object JsonInput extends ujson.JsVisitor[Option[Value], Option[Value]]:
  def visitNull(index: Int) = None
  def visitTrue(index: Int) = Some(Value.Flag(true))
  def visitFalse(index: Int) = Some(Value.Flag(false))
  def visitString(s: CharSequence, index: Int) = Some(Value.Text(s.toString))
  def visitFloat64StringParts(s: CharSequence, decimal: Int, exponent: Int, index: Int) =
    Some(s.toString.toLongOption.fold[Value](Value.Other)(Value.Whole.apply))

  def visitArray(length: Int, index: Int) = new ArrVisitor[Option[Value], Option[Value]]:
    def subVisitor = JsonInput
    def visitValue(v: Option[Value], index: Int): Unit = ()
    def visitEnd(index: Int) = Some(Value.Array)

  def visitJsonableObject(length: Int, index: Int) = new ObjVisitor[Option[Value], Option[Value]]:
    private var key = ""
    private var fields = Map.empty[String, Value]
    def subVisitor = JsonInput
    def visitKey(index: Int) = ujson.Value
    def visitKeyValue(v: Any): Unit = key = v.asInstanceOf[ujson.Str].value
    def visitValue(v: Option[Value], index: Int): Unit =
      fields = v.fold(fields.removed(key))(value => fields.updated(key, value))
    def visitEnd(index: Int) = Some(Value.Table(fields))
end JsonInput
