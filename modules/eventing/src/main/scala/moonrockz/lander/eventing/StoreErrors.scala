package moonrockz.lander.eventing

import moonrockz.eventing.*

/** What a caller can do about a failure. */
enum FailureDisposition(val label: String):
  case TransientConflict extends FailureDisposition("transient_conflict")
  case Duplicate extends FailureDisposition("duplicate")
  case Permanent extends FailureDisposition("permanent")

/** One kind for each case of a store error. `label` is its fixed name in logs. */
enum StoreErrorKind(val label: String):
  case ConcurrencyConflict extends StoreErrorKind("concurrency_conflict")
  case DuplicateEventId extends StoreErrorKind("duplicate_event_id")
  case InvalidStream extends StoreErrorKind("invalid_stream")
  case CodecError extends StoreErrorKind("codec")
  case StorageError extends StoreErrorKind("storage")

  def isConflict: Boolean = disposition == FailureDisposition.TransientConflict
  def disposition: FailureDisposition = this match
    case ConcurrencyConflict => FailureDisposition.TransientConflict
    case DuplicateEventId => FailureDisposition.Duplicate
    case InvalidStream | CodecError | StorageError => FailureDisposition.Permanent

object StoreErrorKind:
  def classify(error: EventStoreError): StoreErrorKind = error match
    case _: EventStoreError.ConcurrencyConflict => ConcurrencyConflict
    case _: EventStoreError.DuplicateEventId => DuplicateEventId
    case _: EventStoreError.InvalidStream => InvalidStream
    case _: EventStoreError.CodecError => CodecError
    case _: EventStoreError.StorageError => StorageError
