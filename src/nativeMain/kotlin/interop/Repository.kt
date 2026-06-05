@file:OptIn(ExperimentalForeignApi::class)

package interop

import kotlinx.cinterop.*
import libgit2.*

typealias git_repository = cnames.structs.git_repository
typealias git_index = cnames.structs.git_index
typealias git_tree = cnames.structs.git_tree
typealias git_commit = cnames.structs.git_commit
typealias git_revwalk = cnames.structs.git_revwalk

data class Commiter(val name: String, val email: String)
data class CommitInfo(val hash: String, val message: String, val authorName: String, val authorEmail: String)


class Repository(val path: String) : AutoCloseable {

    private var _repo: CPointer<git_repository>? = null

    val repo: CPointer<git_repository>
        get() = _repo ?: throw IllegalStateException("Repository is not initialized or opened. Call init() first.")

    init {
        git_libgit2_init()
    }

    fun init() {
        if (_repo != null) return
        memScoped {
            val repoPtr = alloc<CPointerVar<git_repository>>()
            val initError = git_repository_init(repoPtr.ptr, path, 0u)
            if (initError < 0) {
                val errorMsg = git_error_last()?.pointed?.message?.toKString()
                throw Exception("Failed to initialize repository: $errorMsg")
            }
            _repo = repoPtr.value
        }
    }

    fun add(filePath: String) {
        memScoped {
            val indexPtr = alloc<CPointerVar<git_index>>()
            val errIndex = git_repository_index(indexPtr.ptr, repo)
            if (errIndex < 0) {
                val errorMsg = git_error_last()?.pointed?.message?.toKString()
                throw Exception("Failed to get repository index: $errorMsg")
            }
            val index = indexPtr.value!!
            try {
                val errAdd = git_index_add_bypath(index, filePath)
                if (errAdd < 0) {
                    val errorMsg = git_error_last()?.pointed?.message?.toKString()
                    throw Exception("Failed to add file $filePath to index: $errorMsg")
                }
                val errWrite = git_index_write(index)
                if (errWrite < 0) {
                    val errorMsg = git_error_last()?.pointed?.message?.toKString()
                    throw Exception("Failed to write index: $errorMsg")
                }
            } finally {
                git_index_free(index)
            }
        }
    }

    fun commit(message: String, commiter: Commiter): String {
        return memScoped {
            // 1. Get index
            val indexPtr = alloc<CPointerVar<git_index>>()
            var err = git_repository_index(indexPtr.ptr, repo)
            if (err < 0) {
                val errorMsg = git_error_last()?.pointed?.message?.toKString()
                throw Exception("Failed to get repository index: $errorMsg")
            }
            val index = indexPtr.value!!
            
            // 2. Write tree from index
            val treeOid = alloc<git_oid>()
            err = git_index_write_tree(treeOid.ptr, index)
            git_index_free(index)
            if (err < 0) {
                val errorMsg = git_error_last()?.pointed?.message?.toKString()
                throw Exception("Failed to write tree from index: $errorMsg")
            }

            // 3. Look up the tree
            val treePtr = alloc<CPointerVar<git_tree>>()
            err = git_tree_lookup(treePtr.ptr, repo, treeOid.ptr)
            if (err < 0) {
                val errorMsg = git_error_last()?.pointed?.message?.toKString()
                throw Exception("Failed to lookup tree: $errorMsg")
            }
            val tree = treePtr.value!!

            // 4. Create Signature
            val signaturePtr = alloc<CPointerVar<git_signature>>()
            err = git_signature_now(signaturePtr.ptr, commiter.name, commiter.email)
            if (err < 0) {
                git_tree_free(tree)
                val errorMsg = git_error_last()?.pointed?.message?.toKString()
                throw Exception("Failed to create signature: $errorMsg")
            }
            val signature = signaturePtr.value!!

            // 5. Create Commit (with parent HEAD if it exists)
            val headOid = alloc<git_oid>()
            val parentCommits = alloc<CPointerVar<git_commit>>()
            var parentCount = 0uL

            val errHead = git_reference_name_to_id(headOid.ptr, repo, "HEAD")
            if (errHead == 0) {
                val parentCommitPtr = alloc<CPointerVar<git_commit>>()
                val errLookup = git_commit_lookup(parentCommitPtr.ptr, repo, headOid.ptr)
                if (errLookup == 0) {
                    parentCommits.value = parentCommitPtr.value
                    parentCount = 1uL
                }
            }

            val commitOid = alloc<git_oid>()
            val commitError = git_commit_create(
                commitOid.ptr,
                repo,
                "HEAD",
                signature,
                signature,
                "UTF-8",
                message,
                tree,
                parentCount,
                if (parentCount > 0uL) parentCommits.ptr else null
            )

            if (parentCount > 0uL && parentCommits.value != null) {
                git_commit_free(parentCommits.value)
            }
            git_signature_free(signature)
            git_tree_free(tree)

            if (commitError < 0) {
                val errorMsg = git_error_last()?.pointed?.message?.toKString()
                throw Exception("Failed to create commit: $errorMsg")
            }

            val commitIdStr = git_oid_tostr_s(commitOid.ptr)?.toKString() ?: ""
            commitIdStr
        }
    }

    fun log() {
        memScoped {
            val headOid = alloc<git_oid>()
            val errHead = git_reference_name_to_id(headOid.ptr, repo, "HEAD")
            if (errHead < 0) {
                println("No commits found.")
                return
            }

            val walkPtr = alloc<CPointerVar<git_revwalk>>()
            val walkError = git_revwalk_new(walkPtr.ptr, repo)
            if (walkError < 0) {
                val errorMsg = git_error_last()?.pointed?.message?.toKString()
                throw Exception("Failed to create revision walker: $errorMsg")
            }
            val walk = walkPtr.value!!
            try {
                git_revwalk_push_head(walk)

                val oid = alloc<git_oid>()
                while (git_revwalk_next(oid.ptr, walk) == 0) {
                    val commitVar = alloc<CPointerVar<git_commit>>()
                    if (git_commit_lookup(commitVar.ptr, repo, oid.ptr) == 0) {
                        val commit = commitVar.value!!
                        val message = git_commit_message(commit)?.toKString()?.trim() ?: ""
                        val author = git_commit_author(commit)
                        val name = author?.pointed?.name?.toKString() ?: "Unknown"
                        val email = author?.pointed?.email?.toKString() ?: "unknown@example.com"
                        val commitIdStr = git_oid_tostr_s(oid.ptr)?.toKString() ?: ""
                        println("$commitIdStr: $message [$name <$email>]")
                        git_commit_free(commit)
                    }
                }
            } finally {
                git_revwalk_free(walk)
            }
        }
    }

    fun getCommits(): List<CommitInfo> {
        val result = mutableListOf<CommitInfo>()
        memScoped {
            val headOid = alloc<git_oid>()
            val errHead = git_reference_name_to_id(headOid.ptr, repo, "HEAD")
            if (errHead < 0) {
                return emptyList()
            }

            val walkPtr = alloc<CPointerVar<git_revwalk>>()
            val walkError = git_revwalk_new(walkPtr.ptr, repo)
            if (walkError < 0) {
                val errorMsg = git_error_last()?.pointed?.message?.toKString()
                throw Exception("Failed to create revision walker: $errorMsg")
            }
            val walk = walkPtr.value!!
            try {
                git_revwalk_push_head(walk)

                val oid = alloc<git_oid>()
                while (git_revwalk_next(oid.ptr, walk) == 0) {
                    val commitVar = alloc<CPointerVar<git_commit>>()
                    if (git_commit_lookup(commitVar.ptr, repo, oid.ptr) == 0) {
                        val commit = commitVar.value!!
                        val message = git_commit_message(commit)?.toKString()?.trim() ?: ""
                        val author = git_commit_author(commit)
                        val name = author?.pointed?.name?.toKString() ?: "Unknown"
                        val email = author?.pointed?.email?.toKString() ?: "unknown@example.com"
                        val commitIdStr = git_oid_tostr_s(oid.ptr)?.toKString() ?: ""
                        result.add(CommitInfo(commitIdStr, message, name, email))
                        git_commit_free(commit)
                    }
                }
            } finally {
                git_revwalk_free(walk)
            }
        }
        return result
    }

    override fun close() {
        _repo?.let {
            git_repository_free(it)
            _repo = null
        }
        git_libgit2_shutdown()
    }
}
