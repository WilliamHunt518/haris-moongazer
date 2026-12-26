#include "Dataset.h"

#include "Async/Async.h"
#include "Companion.h"
#include "Components/ExponentialHeightFogComponent.h"
#include "Dom/JsonObject.h"
#include "Engine/World.h"
#include "HAL/FileManager.h"
#include "ImageUtils.h"
#include "Misc/CommandLine.h"
#include "Misc/FileHelper.h"
#include "Misc/Parse.h"
#include "Misc/Paths.h"
#include "Place.h"
#include "Serialization/JsonSerializer.h"

DEFINE_LOG_CATEGORY_STATIC(LogHarisDataset, Log, All);

namespace
{
	constexpr double Half = ACompanion::MarkerMetres * 50, Thick = 30; // centimetres
	constexpr int32 Across = 11;          // points looked at along each side of a block
	constexpr int32 PicturesAWeather = 10;
	constexpr int32 FramesToSettle = 30;  // the light of the sky is worked out a little in each frame
	constexpr double LeastSeen = 0.1;     // less than this of a block in sight, and it is left out of annotations.json

	TSharedRef<FJsonValue> Number(double Value, double Step = 0.001)
	{
		return MakeShared<FJsonValueNumberString>(FString::SanitizeFloat(FMath::GridSnap(Value, Step)));
	}

	TArray<TSharedPtr<FJsonValue>> Numbers(std::initializer_list<double> Values, double Step = 0.001)
	{
		TArray<TSharedPtr<FJsonValue>> List;
		for (const double Value : Values)
		{
			List.Add(Number(Value, Step));
		}
		return List;
	}

	bool Write(const FString& File, const TSharedRef<FJsonObject>& Json)
	{
		FString Text;
		FJsonSerializer::Serialize(Json, TJsonWriterFactory<TCHAR, TCondensedJsonPrintPolicy<TCHAR>>::Create(&Text));
		return FFileHelper::SaveStringToFile(Text, *File, FFileHelper::EEncodingOptions::ForceUTF8WithoutBOM);
	}
}

ADataset::ADataset()
{
	PrimaryActorTick.bCanEverTick = true;
	PrimaryActorTick.TickGroup = TG_PostPhysics;
}

void ADataset::BeginPlay()
{
	Super::BeginPlay();
	const TCHAR* Line = FCommandLine::Get();
	FParse::Value(Line, TEXT("Dataset="), Wanted);
	FParse::Value(Line, TEXT("DatasetSeed="), Seed);
	FParse::Value(Line, TEXT("DatasetWidth="), Width);
	FParse::Value(Line, TEXT("DatasetHeight="), Height);
	Width = FMath::Clamp(Width, 64, 3840);
	Height = FMath::Clamp(Height, 64, 2160);
	PlaceName = TEXT("Common");
	FParse::Value(Line, TEXT("DatasetPlace="), PlaceName);
	Out = FPaths::ConvertRelativePathToFull(FPaths::ProjectDir() / FString::Printf(TEXT("../../local-data/datasets/%s-%d"), *PlaceName, Seed));
	FParse::Value(Line, TEXT("DatasetOut="), Out);
	bWeather = FParse::Param(Line, TEXT("DatasetWeather"));
	Chance.Initialize(Seed);
	Started = FPlatformTime::Seconds();
}

void ADataset::Stop(const FString& Why)
{
	bOver = true;
	if (!Why.IsEmpty())
	{
		UE_LOG(LogHarisDataset, Error, TEXT("%s"), *Why);
	}
	FPlatformMisc::RequestExitWithStatus(false, Why.IsEmpty() ? 0 : 1);
}

bool ADataset::Begin()
{
	const FString Folder = With->Places / PlaceName;
	FString Text;
	TSharedPtr<FJsonObject> About;
	if (!FPaths::FileExists(Folder / TEXT("place.bin")) || !FFileHelper::LoadFileToString(Text, *(Folder / TEXT("place.json"))) || !FJsonSerializer::Deserialize(TJsonReaderFactory<>::Create(Text), About))
	{
		Stop(TEXT("There is no place in ") + Folder);
		return false;
	}
	// So that two sets are never mixed up
	if (FPaths::FileExists(Out / TEXT("annotations.json")) || FPaths::DirectoryExists(Out / TEXT("pictures")))
	{
		Stop(TEXT("There is a set already in ") + Out + TEXT(". Give another folder with -DatasetOut="));
		return false;
	}
	if (!IFileManager::Get().MakeDirectory(*(Out / TEXT("pictures")), true))
	{
		Stop(TEXT("Can't make the folder ") + Out);
		return false;
	}
	const TSharedPtr<FJsonObject> Centre = About->GetObjectField(TEXT("centre"));
	Lat = Centre->GetNumberField(TEXT("lat"));
	World = MakeShared<FJsonObject>();
	World->SetStringField(TEXT("name"), TEXT("Pictures of ") + PlaceName);
	World->SetStringField(TEXT("terrain"), PlaceName + TEXT(".geojson"));
	World->SetObjectField(TEXT("centre"), Centre);
	World->SetArrayField(TEXT("targets"), {});
	const TSharedRef<FJsonObject> Conditions = MakeShared<FJsonObject>();
	for (const TCHAR* Name : { TEXT("hour"), TEXT("fog"), TEXT("rain"), TEXT("cloud") })
	{
		double Value = FCString::Strcmp(Name, TEXT("hour")) == 0 ? 13 : 0;
		FParse::Value(FCommandLine::Get(), *(FString(TEXT("-")) + Name + TEXT("=")), Value);
		Conditions->SetNumberField(Name, Value);
	}
	World->SetObjectField(TEXT("conditions"), Conditions);
	With->ReadWorld(World);
	return true;
}

void ADataset::NewWeather()
{
	const TSharedRef<FJsonObject> Conditions = MakeShared<FJsonObject>();
	const double Rain = Chance.FRand() < 0.3 ? Chance.FRandRange(0.1f, 1.f) : 0;
	Conditions->SetNumberField(TEXT("hour"), FMath::GridSnap(Chance.FRandRange(5.f, 21.f), 0.1f)); // the sun is up from 6 to 18
	Conditions->SetNumberField(TEXT("fog"), Chance.FRand() < 0.4 ? FMath::GridSnap(Chance.FRandRange(0.05f, 0.7f), 0.01f) : 0);
	Conditions->SetNumberField(TEXT("rain"), FMath::GridSnap(Rain, 0.01));
	Conditions->SetNumberField(TEXT("cloud"), FMath::GridSnap(FMath::Max(Rain > 0 ? 0.7 : 0.0, Chance.FRand() < 0.5 ? Chance.FRand() : 0), 0.01));
	World->SetObjectField(TEXT("conditions"), Conditions);
	With->SetWeather(World, Lat);
}

void ADataset::Tick(float DeltaSeconds)
{
	Super::Tick(DeltaSeconds);
	if (bOver)
	{
		return;
	}
	if (!bBegun)
	{
		bBegun = Begin();
		Wait = FramesToSettle;
		return;
	}
	// What hides a block is known once the shapes of the buildings are ready, which is done beside the drawing
	if (!With->Place->IsReady())
	{
		if (FPlatformTime::Seconds() - Started > 300)
		{
			Stop(TEXT("The buildings weren't ready after 5 minutes"));
		}
		return;
	}
	if (Wait > 0)
	{
		if (--Wait > 0)
		{
			return;
		}
		Ready = Ready > 0 ? Ready : FPlatformTime::Seconds();
	}
	else if (bWeather && Taken % PicturesAWeather == 0)
	{
		NewWeather();
		Wait = FramesToSettle;
		return;
	}
	if (Trials > 0)
	{
		Take();
		if (--Trials == 0)
		{
			Chance.Initialize(Seed);
			Wait = FramesToSettle;
		}
		return;
	}
	Take();
	if (!bOver && ++Taken == Wanted)
	{
		Finish();
	}
	else if (!bOver && Taken % 50 == 0)
	{
		UE_LOG(LogHarisDataset, Display, TEXT("%d of %d pictures"), Taken, Wanted);
	}
}

bool ADataset::Hang(FVector& Eye, FRotator& Way)
{
	const double Reach = With->Place->Reach() - 25000; // the edge of the place is seldom in the picture
	for (int32 Try = 0; Try < 200; ++Try)
	{
		const double X = Chance.FRandRange(-1.f, 1.f) * Reach, Y = Chance.FRandRange(-1.f, 1.f) * Reach;
		Eye = FVector(X, Y, With->Place->GroundAt(X, Y) + Chance.FRandRange(2000.f, 12000.f));
		Way = FRotator(-Chance.FRandRange(45.f, 90.f), Chance.FRandRange(-180.f, 180.f), 0);
		// Not in a tree or a house, nor right above one
		if (!Hidden(Eye, Eye + FVector(0, 0, 6000)) && !Hidden(Eye, Eye - FVector(0, 0, 500)) && !Hidden(Eye, Eye + Way.Vector() * 800))
		{
			return true;
		}
	}
	return false;
}

bool ADataset::Lay(const FVector2D& Near, const FString& Where, FBlock& Block)
{
	const APlace& Place = *With->Place;
	FVector2D At = Near;
	if (Where == TEXT("trees"))
	{
		const FVector* Tree = Place.Nearest(Place.Trees, Near);
		if (!Tree)
		{
			return false;
		}
		// Under the edge of its crown, on the side that this point is
		const FVector2D Trunk(Tree->X, Tree->Y);
		At = Trunk + (Near - Trunk).GetSafeNormal() * Tree->Z * Chance.FRandRange(0.5f, 1.2f);
	}
	else if (Where == TEXT("building"))
	{
		const FVector* Wall = Place.Nearest(Place.Walls, Near);
		if (!Wall)
		{
			return false;
		}
		const FVector2D Foot(Wall->X, Wall->Y);
		At = Foot + (Near - Foot).GetSafeNormal() * Chance.FRandRange(150.f, 500.f);
	}
	const double Reach = Place.Reach() - 2 * Half, Turn = FMath::DegreesToRadians(Chance.FRandRange(0.f, 360.f));
	if (FMath::Abs(At.X) > Reach || FMath::Abs(At.Y) > Reach || (Where == TEXT("open") && Place.WoodAt(At.X, At.Y) > 0))
	{
		return false;
	}
	for (int32 I = 0; I < 9; ++I)
	{
		if (Place.IsCovered(At.X + (I % 3 - 1) * Half * 1.3, At.Y + (I / 3 - 1) * Half * 1.3)) // by water or a building
		{
			return false;
		}
	}
	for (const FBlock& Other : Blocks)
	{
		if (FVector2D::Distance(FVector2D(Other.At.GetLocation()), At) < 4 * Half)
		{
			return false;
		}
	}
	// It lies along the slope
	const FVector Up = FVector(Place.GroundAt(At.X - Half, At.Y) - Place.GroundAt(At.X + Half, At.Y), Place.GroundAt(At.X, At.Y - Half) - Place.GroundAt(At.X, At.Y + Half), 2 * Half).GetSafeNormal();
	const FVector Middle(At.X, At.Y, Place.GroundAt(At.X, At.Y));
	Block = { FTransform(FRotationMatrix::MakeFromZX(Up, FVector(FMath::Cos(Turn), FMath::Sin(Turn), 0)).ToQuat(), Middle), Where };
	return true;
}

void ADataset::Scatter(const FVector& Eye, const FRotator& Way)
{
	Blocks.Empty();
	// Now and then nothing at all, which a detector has to learn too
	const int32 Count = Chance.FRand() < 0.1 ? 0 : Chance.RandRange(1, 6);
	const double Wide = FMath::Tan(FMath::DegreesToRadians(ACompanion::FieldOfView / 2.0)), Tall = Wide * Height / Width;
	for (int32 Try = 0; Try < 60 && Blocks.Num() < Count; ++Try)
	{
		// A point of the picture, and what is there on the ground
		const FVector Ray = Way.RotateVector(FVector(1, Chance.FRandRange(-0.95f, 0.95f) * Wide, Chance.FRandRange(-0.95f, 0.95f) * Tall)).GetSafeNormal();
		FVector At = Eye;
		for (int32 Step = 0; Step < 600 && At.Z > With->Place->GroundAt(At.X, At.Y); ++Step)
		{
			At += Ray * 100;
		}
		const TCHAR* Kinds[] = { TEXT("open"), TEXT("trees"), TEXT("building") };
		FBlock Block;
		if (Lay(FVector2D(At), Kinds[Chance.RandHelper(3)], Block))
		{
			Blocks.Add(Block);
		}
	}
}

bool ADataset::Hidden(const FVector& From, const FVector& To) const
{
	FCollisionQueryParams Look;
	Look.bTraceComplex = true; // leaf by leaf
	FHitResult Hit;
	if (GetWorld()->LineTraceSingleByChannel(Hit, From, To, ECC_Visibility, Look))
	{
		return true;
	}
	// The ground can't be hit, so the hills are asked by themselves
	const int32 Steps = FMath::Clamp(static_cast<int32>(FVector::Dist(From, To) / 400), 2, 100);
	for (int32 I = 1; I < Steps; ++I)
	{
		const FVector At = FMath::Lerp(From, To, static_cast<double>(I) / Steps);
		if (At.Z < With->Place->GroundAt(At.X, At.Y) - 10)
		{
			return true;
		}
	}
	return false;
}

void ADataset::Take()
{
	FVector Eye;
	FRotator Way;
	if (!Hang(Eye, Way))
	{
		Stop(TEXT("Found nowhere for the drone to be"));
		return;
	}
	Scatter(Eye, Way);
	for (AActor* Marker : With->Markers)
	{
		Marker->SetActorHiddenInGame(true);
	}
	for (int32 I = 0; I < Blocks.Num(); ++I)
	{
		if (!With->Markers.IsValidIndex(I))
		{
			With->Markers.Add(With->MakeMarker(true));
		}
		AActor* Marker = With->Markers[I];
		Marker->SetActorHiddenInGame(false);
		Marker->SetActorLocationAndRotation(Blocks[I].At.TransformPosition(FVector(0, 0, Thick / 2)), Blocks[I].At.GetRotation());
	}
	With->ShowHeat();

	const FVector Going = FRotator(0, Chance.FRandRange(-180.f, 180.f), 0).Vector() * Chance.FRandRange(0.f, 1000.f);
	const double Turning = Chance.FRandRange(-15.f, 15.f);
	TArray<FColor> Pixels;
	if (!With->Photograph(Eye, Way, nullptr, Going, Turning, Width, Height, Chance.FRand() * 6000, Pixels))
	{
		Stop(TEXT("Couldn't read the picture back"));
		return;
	}
	if (Trials > 0)
	{
		return;
	}

	const FString Name = FString::Printf(TEXT("%05d"), Taken + 1), Picture = TEXT("pictures") / Name + TEXT(".jpg");
	const FTransform View(Way, Eye);
	const double Wide = FMath::Tan(FMath::DegreesToRadians(ACompanion::FieldOfView / 2.0)), Tall = Wide * Height / Width;
	const double SunUp = FMath::RadiansToDegrees(FMath::Asin(With->SunWay.Z));
	TArray<TSharedPtr<FJsonValue>> Targets;
	for (const FBlock& Block : Blocks)
	{
		FBox2D Box(ForceInit), Seen(ForceInit);
		int32 Clear = 0, Shaded = 0;
		auto Project = [&](const FVector& Point)
		{
			const FVector P = View.InverseTransformPosition(Point); // X ahead, Y right, Z up. The drone is never level with a block
			const double X = FMath::Max(P.X, 1.0);
			return With->Optics.Through(FVector2D(0.5 + P.Y / X / Wide / 2, 0.5 - P.Z / X / Tall / 2), Wide / Tall) * FVector2D(Width, Height);
		};
		for (int32 I = 0; I < Across * Across; ++I)
		{
			const FVector2D On(2.0 * (I % Across) / (Across - 1) - 1, 2.0 * (I / Across) / (Across - 1) - 1);
			const FVector Point = Block.At.TransformPosition(FVector(On.X * Half, On.Y * Half, Thick + 1));
			const FVector2D At = Project(Point);
			Box += At;
			if (FMath::Abs(On.X) == 1 && FMath::Abs(On.Y) == 1)
			{
				Box += Project(Block.At.TransformPosition(FVector(On.X * Half, On.Y * Half, 0))); // the corners below
			}
			if (At.X >= 0 && At.X <= Width && At.Y >= 0 && At.Y <= Height && !Hidden(Eye, Point))
			{
				++Clear;
				Seen += At;
			}
			Shaded += SunUp > 0 && Hidden(Point, Point + With->SunWay * 60000);
		}
		const FBox2D Frame(FVector2D::ZeroVector, FVector2D(Width, Height));
		if (!Frame.Intersect(Box))
		{
			continue;
		}
		Box = Frame.Overlap(Box);
		const FVector Middle = Block.At.TransformPosition(FVector(0, 0, Thick));
		const double Visible = static_cast<double>(Clear) / (Across * Across), Shadow = static_cast<double>(Shaded) / (Across * Across), ThroughFog = With->ThroughFog(Eye, Middle);
		double AtLat, AtLng, AtHeight;
		With->Place->Whereabouts(Middle, AtLat, AtLng, AtHeight);
		const FVector2D Size = Box.GetSize();
		const TSharedRef<FJsonObject> Target = MakeShared<FJsonObject>();
		Target->SetStringField(TEXT("label"), TEXT("target"));
		Target->SetArrayField(TEXT("box"), Numbers({ Box.Min.X, Box.Min.Y, Size.X, Size.Y }, 0.1));
		if (Clear > 0)
		{
			Target->SetArrayField(TEXT("seen_box"), Numbers({ Seen.Min.X, Seen.Min.Y, Seen.GetSize().X, Seen.GetSize().Y }, 0.1));
		}
		Target->SetField(TEXT("distance"), Number(FVector::Dist(Eye, Middle) / 100, 0.01));
		Target->SetField(TEXT("visible"), Number(Visible));
		Target->SetField(TEXT("through_fog"), Number(ThroughFog));
		if (SunUp > 0)
		{
			Target->SetField(TEXT("shadow"), Number(Shadow));
			Target->SetBoolField(TEXT("in_shadow"), Shadow > 0.5);
		}
		Target->SetStringField(TEXT("where"), Block.Where);
		Target->SetField(TEXT("lat"), Number(AtLat, 1e-7));
		Target->SetField(TEXT("lng"), Number(AtLng, 1e-7));
		Targets.Add(MakeShared<FJsonValueObject>(Target));

		if (Visible >= LeastSeen && ThroughFog >= 0.05)
		{
			const TSharedRef<FJsonObject> Note = MakeShared<FJsonObject>();
			Note->SetNumberField(TEXT("id"), Notes.Num() + 1);
			Note->SetNumberField(TEXT("image_id"), Taken + 1);
			Note->SetNumberField(TEXT("category_id"), 1);
			Note->SetArrayField(TEXT("bbox"), Numbers({ Box.Min.X, Box.Min.Y, Size.X, Size.Y }, 0.1));
			Note->SetField(TEXT("area"), Number(Size.X * Size.Y, 0.1));
			Note->SetNumberField(TEXT("iscrowd"), 0);
			Note->SetField(TEXT("visible"), Number(Visible));
			Notes.Add(MakeShared<FJsonValueObject>(Note));
		}
	}

	double EyeLat, EyeLng, EyeHeight;
	With->Place->Whereabouts(Eye, EyeLat, EyeLng, EyeHeight);
	const TSharedRef<FJsonObject> Camera = MakeShared<FJsonObject>();
	Camera->SetField(TEXT("lat"), Number(EyeLat, 1e-7));
	Camera->SetField(TEXT("lng"), Number(EyeLng, 1e-7));
	Camera->SetField(TEXT("height"), Number(EyeHeight, 0.01));
	Camera->SetField(TEXT("heading"), Number(FMath::Fmod(Way.Yaw + 450, 360.0), 0.01));
	Camera->SetField(TEXT("tilt"), Number(-Way.Pitch, 0.01));
	Camera->SetField(TEXT("fov"), Number(ACompanion::FieldOfView, 0.01));
	Camera->SetField(TEXT("speed"), Number(Going.Size() / 100, 0.01));
	const TSharedRef<FJsonObject> Conditions = MakeShared<FJsonObject>(*World->GetObjectField(TEXT("conditions")));
	Conditions->SetField(TEXT("sun_up"), Number(SunUp, 0.1));
	Conditions->SetBoolField(TEXT("thermal"), With->bThermal);
	const TSharedRef<FJsonObject> About = MakeShared<FJsonObject>();
	About->SetStringField(TEXT("picture"), Picture);
	About->SetNumberField(TEXT("width"), Width);
	About->SetNumberField(TEXT("height"), Height);
	About->SetStringField(TEXT("place"), PlaceName);
	About->SetObjectField(TEXT("camera"), Camera);
	About->SetObjectField(TEXT("conditions"), Conditions);
	About->SetArrayField(TEXT("targets"), Targets);

	const TSharedRef<FJsonObject> Image = MakeShared<FJsonObject>();
	Image->SetNumberField(TEXT("id"), Taken + 1);
	Image->SetStringField(TEXT("file_name"), Picture);
	Image->SetNumberField(TEXT("width"), Width);
	Image->SetNumberField(TEXT("height"), Height);
	Images.Add(MakeShared<FJsonValueObject>(Image));

	// Written beside the next pictures, but not too many at once
	if (Writing.Num() >= 16)
	{
		if (!Writing[0].Get())
		{
			Stop(TEXT("Couldn't write to ") + Out);
			return;
		}
		Writing.RemoveAt(0);
	}
	Writing.Add(Async(EAsyncExecution::ThreadPool, [Pixels = MoveTemp(Pixels), About, W = Width, H = Height, File = Out / TEXT("pictures") / Name]()
	{
		TArray64<uint8> Jpeg;
		FImageUtils::CompressImage(Jpeg, TEXT("jpg"), FImageView(Pixels.GetData(), W, H), 92);
		return FFileHelper::SaveArrayToFile(Jpeg, *(File + TEXT(".jpg"))) && Write(File + TEXT(".json"), About);
	}));
}

void ADataset::Finish()
{
	bool bWritten = true;
	for (TFuture<bool>& One : Writing)
	{
		bWritten &= One.Get();
	}
	const TSharedRef<FJsonObject> Info = MakeShared<FJsonObject>();
	Info->SetStringField(TEXT("description"), FString::Printf(TEXT("Made-up pictures of %s from Eardstapa, seed %d. Map data (c) OpenStreetMap contributors (ODbL)"), *PlaceName, Seed));
	const TSharedRef<FJsonObject> Category = MakeShared<FJsonObject>();
	Category->SetNumberField(TEXT("id"), 1);
	Category->SetStringField(TEXT("name"), TEXT("target"));
	const TSharedRef<FJsonObject> Set = MakeShared<FJsonObject>();
	Set->SetObjectField(TEXT("info"), Info);
	Set->SetArrayField(TEXT("images"), Images);
	Set->SetArrayField(TEXT("annotations"), Notes);
	Set->SetArrayField(TEXT("categories"), { MakeShared<FJsonValueObject>(Category) });
	if (!bWritten || !Write(Out / TEXT("annotations.json"), Set))
	{
		Stop(TEXT("Couldn't write to ") + Out);
		return;
	}
	const double Took = FPlatformTime::Seconds() - Ready;
	UE_LOG(LogHarisDataset, Display, TEXT("Done: %d pictures with %d targets in %.1f s, %.1f a second, after %.1f s of getting ready. They are in %s"), Taken, Notes.Num(), Took, Taken / Took, Ready - Started, *Out);
	Stop(FString());
}
