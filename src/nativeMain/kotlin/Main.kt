@file:OptIn(ExperimentalForeignApi::class)

import kotlinx.cinterop.*
import libgit2.*

typealias git_repository = cnames.structs.git_repository
typealias git_index = cnames.structs.git_index
typealias git_tree = cnames.structs.git_tree
typealias git_reference = cnames.structs.git_reference

@OptIn(ExperimentalForeignApi::class)
fun main() {
    git_libgit2_init()

    memScoped {
        val repoPtr = alloc<CPointerVar<git_repository>>()
        val repoPath = "/Users/vaclav.benes/.history/lifeline"

        // 1. Initialize a standard Git repository at the target path
        val initError = git_repository_init(repoPtr.ptr, repoPath, 0u)
        if (initError < 0) {
            println("Failed to initialize repository: ${git_error_last()?.pointed?.message?.toKString()}")
            git_libgit2_shutdown()
            return
        }
        val repo = repoPtr.value!!
        println("Initialized empty Git repository at $repoPath")

        // 2. Open the Repository Index (Staging Area)
        val indexPtr = alloc<CPointerVar<git_index>>()
        val indexError = git_repository_index(indexPtr.ptr, repo)
        if (indexError < 0) {
            println("Failed to get repository index: ${git_error_last()?.pointed?.message?.toKString()}")
            git_repository_free(repo)
            git_libgit2_shutdown()
            return
        }
        val index = indexPtr.value!!

        // 3. Stage a file from your working directory
        git_index_add_bypath(index, "history.txt")
        val writeIndexError = git_index_write(index)
        if (writeIndexError < 0) {
            println("Failed to write index: ${git_error_last()?.pointed?.message?.toKString()}")
            git_index_free(index)
            git_repository_free(repo)
            git_libgit2_shutdown()
            return
        }

        // 4. Write the Index into a Tree object
        val treeOid = alloc<git_oid>()
        val writeTreeError = git_index_write_tree(treeOid.ptr, index)
        if (writeTreeError < 0) {
            println("Failed to write tree: ${git_error_last()?.pointed?.message?.toKString()}")
            git_index_free(index)
            git_repository_free(repo)
            git_libgit2_shutdown()
            return
        }

        val treePtr = alloc<CPointerVar<git_tree>>()
        git_tree_lookup(treePtr.ptr, repo, treeOid.ptr)
        val tree = treePtr.value!!

        // 5. Set up Author and Committer Identities
        val signaturePtr = alloc<CPointerVar<git_signature>>()
        git_signature_now(signaturePtr.ptr, "History Migrator", "migrator@example.com")
        val signature = signaturePtr.value!!

        // 6. Create the initial Commit with proper parent handling
        val commitOid = alloc<git_oid>()
        val parentOids = alloc<CPointerVar<git_oid>>(0)
        val commitError = git_commit_create(
            commitOid.ptr,
            repo,
            "HEAD",
            signature,
            signature,
            "UTF-8",
            "Imported custom history snapshot",
            tree,
            0u,
            parentOids
        )

        if (commitError == 0) {
            println("Successfully committed custom history snapshot!")
        } else {
            val errMsg = git_error_last()?.pointed?.message?.toKString() ?: "Unknown error"
            println("Failed to create commit: $errMsg (code: $commitError)")
        }

        // Cleanup Native Resources
        git_signature_free(signature)
        git_tree_free(tree)
        git_index_free(index)
        git_repository_free(repo)
    }

    git_libgit2_shutdown()
}
