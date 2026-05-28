@file:OptIn(ExperimentalForeignApi::class)

import kotlinx.cinterop.*
import libgit2.*


typealias git_repository = cnames.structs.git_repository
typealias git_index = cnames.structs.git_index
typealias git_tree = cnames.structs.git_tree

@OptIn(ExperimentalForeignApi::class)
fun main() {
    git_libgit2_init()

    memScoped {
        val repoPtr = alloc<CPointerVar<git_repository>>()
        val repoPath = "/Users/vaclav.benes/.history/lifeline"

        // 1. Initialize a standard Git repository at the target path
        // The third argument (0) means "Create a standard repo with a .git folder" (1 would mean a bare repo)
        val initError = git_repository_init(repoPtr.ptr, repoPath, 0u)
        if (initError < 0) {
            println("Failed to initialize repository: ${git_error_last()?.pointed?.message?.toKString()}")
            git_libgit2_shutdown()
            return
        }
        val repo = repoPtr.value!!
        println("Initialized empty Git repository at $repoPath")

        // --- Simulated Step: At this point, you would write your custom
        // --- history files into the `./my_custom_history_repo` folder. ---

        // 2. Open the Repository Index (Staging Area)
        val indexPtr = alloc<CPointerVar<git_index>>()
        git_repository_index(indexPtr.ptr, repo)
        val index = indexPtr.value!!

        // 3. Stage a file from your working directory (e.g., "history.txt")
        git_index_add_bypath(index, "history.txt")
        git_index_write(index) // Persist the index changes to disk

        // 4. Write the Index into a Tree object
        val treeOid = alloc<git_oid>()
        git_index_write_tree(treeOid.ptr, index)

        val treePtr = alloc<CPointerVar<git_tree>>()
        git_tree_lookup(treePtr.ptr, repo, treeOid.ptr)
        val tree = treePtr.value!!

        // 5. Set up Author and Committer Identities
        val signaturePtr = alloc<CPointerVar<git_signature>>()
        git_signature_now(signaturePtr.ptr, "History Migrator", "migrator@example.com")
        val signature = signaturePtr.value!!

        // 6. Create the initial Commit (No parents because it's the first commit)
        val commitOid = alloc<git_oid>()
        val commitError = git_commit_create(
            commitOid.ptr,        // Destination for the new commit ID
            repo,                  // The repository instance
            "HEAD",                // Update HEAD to point to this new commit
            signature,            // Author
            signature,            // Committer
            "UTF-8",              // Message encoding
            "Imported custom history snapshot", // Commit message
            tree,                 // The file tree we just built
            0u,                   // Number of parent commits (0 for initial)
            null                  // Array of parent commits pointer
        )

        if (commitError == 0) {
            println("Successfully committed custom history snapshot!")
        } else {
            println("Failed to create commit: ${git_error_last()?.pointed?.message?.toKString()}")
        }

        // Cleanup Native Resources
        git_signature_free(signature)
        git_tree_free(tree)
        git_index_free(index)
        git_repository_free(repo)
    }

    git_libgit2_shutdown()
}
