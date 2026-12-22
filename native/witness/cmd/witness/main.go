package main

import (
	"os"

	"snitunnel/witness"
)

func main() { witness.Main(os.Args[1:]) }
