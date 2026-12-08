import { Center, Loader } from "@mantine/core";

/** The fallback of a lazy page while its chunk loads. */
export default function LoadingBlock() {
  return (
    <Center mih={200}>
      <Loader />
    </Center>
  );
}
