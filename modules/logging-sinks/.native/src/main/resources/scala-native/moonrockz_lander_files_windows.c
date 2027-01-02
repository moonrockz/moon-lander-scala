// The file system calls of moon-lander-logging on Windows. WindowsCalls.scala declares them.
//
// A path is UTF-8 with `/` separators. A result below zero is the negative error number of
// GetLastError. A descriptor is the number of a HANDLE: Windows uses only the low 32 bits of one.
#ifdef _WIN32
#define WIN32_LEAN_AND_MEAN
#include <windows.h>
#include <stdlib.h>
#include <string.h>

// The number of a failure is never 0, because 0 is a success here.
static int last_error(void) {
    DWORD code = GetLastError();
    return code == 0 || code > 0x7fffffff ? ERROR_GEN_FAILURE : (int)code;
}

static HANDLE handle_of(int descriptor) { return (HANDLE)(LONG_PTR)descriptor; }

static int close_with(HANDLE handle, int result) {
    CloseHandle(handle);
    return result;
}

// `path` for the wide functions, or NULL with the error of GetLastError. The caller frees it.
//
// The form with `\\?\` has no limit of 260 characters. Windows changes nothing in that form, so
// GetFullPathNameW first gives the path that the usual form means: `\` separators and no `..`.
static wchar_t *wide(const char *path) {
    int count = MultiByteToWideChar(CP_UTF8, MB_ERR_INVALID_CHARS, path, -1, NULL, 0);
    if (count == 0)
        return NULL;
    wchar_t *text = malloc((size_t)count * sizeof(wchar_t));
    DWORD size = 0;
    if (text != NULL) {
        MultiByteToWideChar(CP_UTF8, MB_ERR_INVALID_CHARS, path, -1, text, count);
        size = GetFullPathNameW(text, 0, NULL, NULL);
    }
    // Room for the longest prefix, and for the `\*` of a listing.
    wchar_t *full = size == 0 ? NULL : malloc(((size_t)size + 10) * sizeof(wchar_t));
    if (full == NULL) {
        int failed = text == NULL || size != 0 ? ERROR_NOT_ENOUGH_MEMORY : last_error();
        free(text);
        SetLastError((DWORD)failed);
        return NULL;
    }
    wchar_t *plain = full + 8;
    DWORD length = GetFullPathNameW(text, size, plain, NULL);
    free(text);
    if (length == 0 || length >= size) {
        int failed = length == 0 ? last_error() : ERROR_FILENAME_EXCED_RANGE;
        free(full);
        SetLastError((DWORD)failed);
        return NULL;
    }
    const wchar_t *prefix = L"\\\\?\\";
    size_t skipped = 0;
    if (plain[0] == L'\\' && plain[1] == L'\\') {
        // `\\.\` and `\\?\` are complete. `\\server\share` becomes `\\?\UNC\server\share`.
        int complete = (plain[2] == L'.' || plain[2] == L'?') && plain[3] == L'\\';
        prefix = complete ? L"" : L"\\\\?\\UNC\\";
        skipped = complete ? 0 : 2;
    }
    size_t start = wcslen(prefix);
    memmove(full + start, plain + skipped, (length - skipped + 1) * sizeof(wchar_t));
    memcpy(full, prefix, start * sizeof(wchar_t));
    return full;
}

static void drop(wchar_t *path) {
    DWORD code = GetLastError();
    free(path);
    SetLastError(code);
}

// What Windows says about an open entry. WindowsCalls.scala has the same order and numbers.
struct entry {
    long long kind; // 0 regular, 1 directory, 2 link, 3 other
    long long size;
    long long volume;
    long long number_low;
    long long number_high;
};
enum { REGULAR = 0, DIRECTORY = 1, LINK = 2, OTHER = 3 };

static int inspect(HANDLE handle, struct entry *found) {
    memset(found, 0, sizeof *found);
    found->kind = OTHER;
    // A pipe, a console or a device has no file information.
    if (GetFileType(handle) != FILE_TYPE_DISK)
        return 0;
    BY_HANDLE_FILE_INFORMATION info;
    if (!GetFileInformationByHandle(handle, &info))
        return -last_error();
    found->size = (long long)((unsigned long long)info.nFileSizeHigh << 32 | info.nFileSizeLow);
    if (info.dwFileAttributes & FILE_ATTRIBUTE_REPARSE_POINT) {
        // A symbolic link and a junction stand for another name. The other reparse points, such as
        // a deduplicated file, hold their own data, but not as a plain file.
        FILE_ATTRIBUTE_TAG_INFO tag;
        BOOL known = GetFileInformationByHandleEx(handle, FileAttributeTagInfo, &tag, sizeof tag);
        if (known && IsReparseTagNameSurrogate(tag.ReparseTag))
            found->kind = LINK;
        else if (info.dwFileAttributes & FILE_ATTRIBUTE_DIRECTORY)
            found->kind = DIRECTORY;
    } else
        found->kind = info.dwFileAttributes & FILE_ATTRIBUTE_DIRECTORY ? DIRECTORY : REGULAR;
    // The file number of ReFS has 128 bits. A file system that does not give it has the old one.
    FILE_ID_INFO id;
    if (GetFileInformationByHandleEx(handle, FileIdInfo, &id, sizeof id)) {
        found->volume = (long long)id.VolumeSerialNumber;
        memcpy(&found->number_low, id.FileId.Identifier, 8);
        memcpy(&found->number_high, id.FileId.Identifier + 8, 8);
    } else {
        found->volume = info.dwVolumeSerialNumber;
        found->number_low =
            (long long)((unsigned long long)info.nFileIndexHigh << 32 | info.nFileIndexLow);
    }
    return 0;
}

#define SHARE_ALL (FILE_SHARE_READ | FILE_SHARE_WRITE | FILE_SHARE_DELETE)

// The entry at `path`: 0, or the negative error number. A link is followed when `follow` is not 0.
int moonrockz_lander_files_entry(const char *path, int follow, struct entry *found) {
    wchar_t *text = wide(path);
    if (text == NULL)
        return -last_error();
    // The first flag also opens a directory.
    DWORD flags = FILE_FLAG_BACKUP_SEMANTICS | (follow ? 0 : FILE_FLAG_OPEN_REPARSE_POINT);
    HANDLE handle =
        CreateFileW(text, FILE_READ_ATTRIBUTES, SHARE_ALL, NULL, OPEN_EXISTING, flags, NULL);
    drop(text);
    return handle == INVALID_HANDLE_VALUE ? -last_error()
                                          : close_with(handle, inspect(handle, found));
}

// The entry of an open file.
int moonrockz_lander_files_status(int descriptor, struct entry *found) {
    return inspect(handle_of(descriptor), found);
}

int moonrockz_lander_files_make_directory(const char *path) {
    wchar_t *text = wide(path);
    if (text == NULL)
        return -last_error();
    BOOL made = CreateDirectoryW(text, NULL);
    drop(text);
    return made ? 0 : -last_error();
}

// Open a log file to append and to read when `log` is not 0, and the marker to write otherwise.
// A missing file is created and no file is truncated. No program that this process starts gets the
// handle, because it has no security attributes.
int moonrockz_lander_files_open(const char *path, int log) {
    wchar_t *text = wide(path);
    if (text == NULL)
        return -last_error();
    // With this right and without FILE_WRITE_DATA, Windows puts each write at the end of the file.
    DWORD access = log ? FILE_APPEND_DATA | FILE_READ_DATA | SYNCHRONIZE : GENERIC_WRITE;
    // The last flag opens a link itself, so the check below sees the entry that was opened.
    HANDLE handle = CreateFileW(text, access, SHARE_ALL, NULL, OPEN_ALWAYS,
                                FILE_ATTRIBUTE_NORMAL | FILE_FLAG_OPEN_REPARSE_POINT, NULL);
    drop(text);
    if (handle == INVALID_HANDLE_VALUE)
        return -last_error();
    struct entry found;
    int failed = inspect(handle, &found);
    if (failed != 0)
        return close_with(handle, failed);
    if (found.kind != REGULAR)
        return close_with(handle, found.kind == LINK ? -ERROR_STOPPED_ON_SYMLINK
                                                     : -ERROR_CANT_ACCESS_FILE);
    return (int)(LONG_PTR)handle;
}

// Take the exclusive lock of the open file without a wait: 0, or -1 when another open file has a
// lock, or the positive error number. The lock belongs to the open file, as the lock of flock(2).
//
// It covers each byte that a lock can have but one. The JVM adapter locks the first half of them,
// and the pinned adapter locks one byte near the end, so this lock and each of theirs exclude each
// other.
int moonrockz_lander_files_lock(int descriptor) {
    OVERLAPPED start = {0};
    if (LockFileEx(handle_of(descriptor), LOCKFILE_EXCLUSIVE_LOCK | LOCKFILE_FAIL_IMMEDIATELY, 0,
                   MAXDWORD, MAXDWORD, &start))
        return 0;
    int code = last_error();
    return code == ERROR_LOCK_VIOLATION ? -1 : code;
}

// Close the open file, after the end of its lock when `locked` is not 0. Windows ends the lock of
// a closed file at a time of its own. The file is closed also when the end of the lock fails.
int moonrockz_lander_files_close(int descriptor, int locked) {
    HANDLE handle = handle_of(descriptor);
    OVERLAPPED start = {0};
    int failed = locked && !UnlockFileEx(handle, 0, MAXDWORD, MAXDWORD, &start) ? -last_error() : 0;
    if (!CloseHandle(handle) && failed == 0)
        failed = -last_error();
    return failed;
}

// The number of bytes that the file took.
int moonrockz_lander_files_write(int descriptor, const char *bytes, int length) {
    DWORD count = 0;
    BOOL wrote = WriteFile(handle_of(descriptor), bytes, (DWORD)length, &count, NULL);
    return wrote ? (int)count : -last_error();
}

// Read the byte at `offset`: 1, or 0 when the file has no such byte.
int moonrockz_lander_files_read_byte(int descriptor, long long offset, char *byte) {
    OVERLAPPED at = {0};
    at.Offset = (DWORD)offset;
    at.OffsetHigh = (DWORD)(offset >> 32);
    DWORD count = 0;
    if (ReadFile(handle_of(descriptor), byte, 1, &count, &at))
        return (int)count;
    int code = last_error();
    return code == ERROR_HANDLE_EOF ? 0 : -code;
}

int moonrockz_lander_files_remove(const char *path) {
    wchar_t *text = wide(path);
    if (text == NULL)
        return -last_error();
    // This removes a link and not the file that it leads to.
    BOOL removed = DeleteFileW(text);
    drop(text);
    return removed ? 0 : -last_error();
}

struct listing {
    HANDLE search;
    int started; // The first entry comes with the open of the listing.
    WIN32_FIND_DATAW data;
    char name[MAX_PATH * 3 + 1];
};

// A listing of the directory at `path`, or NULL with the positive `*error`.
void *moonrockz_lander_files_list(const char *path, int *error) {
    struct listing *found = calloc(1, sizeof *found);
    wchar_t *text = found == NULL ? NULL : wide(path);
    if (text == NULL) {
        *error = found == NULL ? ERROR_NOT_ENOUGH_MEMORY : last_error();
        free(found);
        return NULL;
    }
    size_t length = wcslen(text);
    if (text[length - 1] != L'\\')
        text[length++] = L'\\';
    text[length++] = L'*';
    text[length] = 0;
    found->search = FindFirstFileW(text, &found->data);
    drop(text);
    if (found->search == INVALID_HANDLE_VALUE) {
        *error = last_error();
        free(found);
        return NULL;
    }
    return found;
}

// The next name, or NULL at the end and at an error. `*error` is 0 at the end. The name is valid
// until the next call.
const char *moonrockz_lander_files_next(void *listing, int *error) {
    struct listing *found = listing;
    *error = 0;
    if (found->started && !FindNextFileW(found->search, &found->data)) {
        int code = last_error();
        *error = code == ERROR_NO_MORE_FILES ? 0 : code;
        return NULL;
    }
    found->started = 1;
    if (WideCharToMultiByte(CP_UTF8, 0, found->data.cFileName, -1, found->name,
                            sizeof found->name, NULL, NULL) == 0) {
        *error = last_error();
        return NULL;
    }
    return found->name;
}

void moonrockz_lander_files_end(void *listing) {
    struct listing *found = listing;
    FindClose(found->search);
    free(found);
}

// Put the text of Windows for the error number `code` in `text`, in English when Windows has it.
// The text is empty when Windows has none.
void moonrockz_lander_files_text(int code, char *text, int size) {
    wchar_t found[512];
    DWORD flags = FORMAT_MESSAGE_FROM_SYSTEM | FORMAT_MESSAGE_IGNORE_INSERTS |
                  FORMAT_MESSAGE_MAX_WIDTH_MASK;
    DWORD english = MAKELANGID(LANG_ENGLISH, SUBLANG_ENGLISH_US);
    DWORD length = FormatMessageW(flags, NULL, (DWORD)code, english, found, 512, NULL);
    if (length == 0)
        length = FormatMessageW(flags, NULL, (DWORD)code, 0, found, 512, NULL);
    while (length > 0 && found[length - 1] == L' ')
        length--;
    int count = WideCharToMultiByte(CP_UTF8, 0, found, (int)length, text, size - 1, NULL, NULL);
    text[count] = 0;
}
#endif
